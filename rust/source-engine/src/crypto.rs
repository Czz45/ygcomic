//! Legado `java.*` 本地桥接真实实现：MD5 / Base64 / AES(ECB,CBC) / Hex / ajax。
//! 在 prelude 与 HELPERS 之后注册到全局 `java` 对象上，覆盖旧版 `md5Encode`/`base64Decode` 假桩。

use aes::cipher::generic_array::GenericArray;
use aes::cipher::{BlockDecrypt, BlockEncrypt, KeyInit};
use aes::{Aes128, Aes192, Aes256};
use base64::Engine as _;
use boa_engine::native_function::NativeFunction;
use boa_engine::object::FunctionObjectBuilder;
use boa_engine::string::JsString;
use boa_engine::{Context, JsError, JsNativeError, JsResult, JsValue, Source};
use md5::{Digest, Md5};
use std::io::Read;
use std::time::Duration;

fn js_err(msg: impl Into<String>) -> JsError {
    JsNativeError::error().with_message(msg.into()).into()
}

fn arg_str(args: &[JsValue], i: usize, context: &mut Context) -> JsResult<String> {
    Ok(args
        .get(i)
        .cloned()
        .unwrap_or_default()
        .to_string(context)?
        .to_std_string_escaped())
}

pub fn md5_hex_bytes(input: &[u8]) -> String {
    let mut h = Md5::new();
    h.update(input);
    let digest = h.finalize();
    let mut out = String::with_capacity(32);
    for b in digest {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

pub fn md5_hex(s: &str) -> String {
    md5_hex_bytes(s.as_bytes())
}

pub fn md5_hex16(s: &str) -> String {
    let full = md5_hex(s);
    full[8..24].to_string()
}

pub fn base64_encode_bytes(bytes: &[u8]) -> String {
    base64::engine::general_purpose::STANDARD.encode(bytes)
}

/// 兼容换行/空格、URL-safe(-_)、缺末尾 = 的 Base64。
pub fn base64_decode_bytes(s: &str) -> Result<Vec<u8>, String> {
    let cleaned: String = s
        .chars()
        .filter(|c| !c.is_whitespace())
        .map(|c| match c {
            '-' => '+',
            '_' => '/',
            other => other,
        })
        .collect();
    let trimmed = cleaned.trim_end_matches('=');
    let mut norm = trimmed.to_string();
    while norm.len() % 4 != 0 {
        norm.push('=');
    }
    base64::engine::general_purpose::STANDARD
        .decode(&norm)
        .map_err(|e| format!("invalid base64: {e}"))
}

fn key_bytes(key: &str) -> Result<Vec<u8>, String> {
    let raw = key.as_bytes().to_vec();
    if matches!(raw.len(), 16 | 24 | 32) {
        return Ok(raw);
    }
    if let Some(hexed) = decode_hex(key) {
        if matches!(hexed.len(), 16 | 24 | 32) {
            return Ok(hexed);
        }
    }
    Err(format!("AES key length must be 16/24/32 bytes, got {}", raw.len()))
}

fn iv_bytes(iv: &str) -> Vec<u8> {
    let raw = iv.as_bytes().to_vec();
    if raw.len() == 16 {
        return raw;
    }
    if let Some(hexed) = decode_hex(iv) {
        if hexed.len() == 16 {
            return hexed;
        }
    }
    if raw.is_empty() {
        return vec![0u8; 16];
    }
    let mut out = vec![0u8; 16];
    let n = raw.len().min(16);
    out[..n].copy_from_slice(&raw[..n]);
    out
}

fn decode_hex(s: &str) -> Option<Vec<u8>> {
    let trimmed = s.trim();
    let stripped = trimmed.strip_prefix("0x").or_else(|| trimmed.strip_prefix("0X")).unwrap_or(trimmed);
    let cleaned: String = stripped.chars().filter(|c| !c.is_whitespace() && *c != ',').collect();
    let s = cleaned.as_str();
    if s.len() % 2 != 0 || s.is_empty() || !s.chars().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    let mut out = Vec::with_capacity(s.len() / 2);
    let bytes = s.as_bytes();
    for i in (0..bytes.len()).step_by(2) {
        let hi = (bytes[i] as char).to_digit(16)? as u8;
        let lo = (bytes[i + 1] as char).to_digit(16)? as u8;
        out.push((hi << 4) | lo);
    }
    Some(out)
}

pub fn hex_encode(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        out.push_str(&format!("{:02x}", b));
    }
    out
}

fn encrypt_one_block(key: &[u8], block: &[u8]) -> [u8; 16] {
    let mut b: GenericArray<u8, _> = GenericArray::from_slice(&block[..16]).clone();
    match key.len() {
        16 => Aes128::new_from_slice(key).unwrap().encrypt_block(&mut b),
        24 => Aes192::new_from_slice(key).unwrap().encrypt_block(&mut b),
        32 => Aes256::new_from_slice(key).unwrap().encrypt_block(&mut b),
        _ => unreachable!("key checked before"),
    }
    let mut out = [0u8; 16];
    out.copy_from_slice(&b);
    out
}

fn decrypt_one_block(key: &[u8], block: &[u8]) -> [u8; 16] {
    let mut b: GenericArray<u8, _> = GenericArray::from_slice(&block[..16]).clone();
    match key.len() {
        16 => Aes128::new_from_slice(key).unwrap().decrypt_block(&mut b),
        24 => Aes192::new_from_slice(key).unwrap().decrypt_block(&mut b),
        32 => Aes256::new_from_slice(key).unwrap().decrypt_block(&mut b),
        _ => unreachable!("key checked before"),
    }
    let mut out = [0u8; 16];
    out.copy_from_slice(&b);
    out
}

struct AesSpec {
    cbc: bool,
    pkcs: bool,
}

fn parse_transformation(t: &str) -> Result<AesSpec, String> {
    let up = t.trim().to_ascii_uppercase();
    let mut parts = up.split('/');
    let algo = parts.next().unwrap_or("AES");
    if !algo.is_empty() && algo != "AES" {
        return Err(format!("unsupported cipher algorithm: {t}"));
    }
    let mode = parts.next().unwrap_or("ECB");
    let pad = parts.next().unwrap_or("PKCS5PADDING");
    let cbc = match mode {
        "ECB" => false,
        "CBC" => true,
        other => return Err(format!("unsupported AES mode: {other}")),
    };
    let pkcs = match pad {
        "PKCS5PADDING" | "PKCS7PADDING" => true,
        "NOPADDING" => false,
        other => return Err(format!("unsupported AES padding: {other}")),
    };
    Ok(AesSpec { cbc, pkcs })
}

pub fn aes_decrypt(data: &[u8], key: &str, transformation: &str, iv: &str) -> Result<Vec<u8>, String> {
    if data.len() % 16 != 0 {
        return Err(format!("AES ciphertext length {} not multiple of 16", data.len()));
    }
    let kb = key_bytes(key)?;
    let spec = parse_transformation(transformation)?;
    let iv = iv_bytes(iv);
    let mut out = Vec::with_capacity(data.len());
    if spec.cbc {
        let mut prev = iv;
        for chunk in data.chunks_exact(16) {
            let dec = decrypt_one_block(&kb, chunk);
            for i in 0..16 {
                out.push(dec[i] ^ prev[i]);
            }
            prev.copy_from_slice(chunk);
        }
    } else {
        for chunk in data.chunks_exact(16) {
            let dec = decrypt_one_block(&kb, chunk);
            out.extend_from_slice(&dec);
        }
    }
    if spec.pkcs {
        if out.is_empty() {
            return Err("empty PKCS7 padded plaintext".into());
        }
        let n = *out.last().unwrap() as usize;
        if n == 0 || n > 16 || n > out.len() || !out[out.len() - n..].iter().all(|&b| b as usize == n) {
            return Err("invalid PKCS5/PKCS7 padding (key/mode/iv mismatch)".into());
        }
        out.truncate(out.len() - n);
    }
    Ok(out)
}

pub fn aes_encrypt(data: &[u8], key: &str, transformation: &str, iv: &str) -> Result<Vec<u8>, String> {
    let kb = key_bytes(key)?;
    let spec = parse_transformation(transformation)?;
    let iv = iv_bytes(iv);
    let mut plain = data.to_vec();
    if spec.pkcs {
        let n = 16 - (plain.len() % 16);
        plain.extend(std::iter::repeat(n as u8).take(n));
    } else if plain.len() % 16 != 0 {
        return Err(format!("NoPadding plaintext length {} not multiple of 16", plain.len()));
    }
    let mut out = Vec::with_capacity(plain.len());
    if spec.cbc {
        let mut prev = iv;
        for chunk in plain.chunks_exact(16) {
            let mut block = [0u8; 16];
            for i in 0..16 {
                block[i] = chunk[i] ^ prev[i];
            }
            let enc = encrypt_one_block(&kb, &block);
            out.extend_from_slice(&enc);
            prev.copy_from_slice(&enc);
        }
    } else {
        for chunk in plain.chunks_exact(16) {
            out.extend_from_slice(&encrypt_one_block(&kb, chunk));
        }
    }
    Ok(out)
}

fn bytes_to_js_array(bytes: &[u8], context: &mut Context) -> JsValue {
    let arr = boa_engine::object::builtins::JsArray::from_iter(
        bytes.iter().map(|b| JsValue::from(*b as i32)),
        context,
    );
    arr.into()
}

fn native_md5_encode(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    Ok(JsValue::from(JsString::from(md5_hex(&s).as_str())))
}

fn native_md5_encode16(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    Ok(JsValue::from(JsString::from(md5_hex16(&s).as_str())))
}

fn native_base64_encode(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    Ok(JsValue::from(JsString::from(
        base64_encode_bytes(s.as_bytes()).as_str(),
    )))
}

fn native_base64_decode(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    let bytes = base64_decode_bytes(&s).map_err(js_err)?;
    let text = String::from_utf8_lossy(&bytes).into_owned();
    Ok(JsValue::from(JsString::from(text.as_str())))
}

fn native_base64_decode_to_bytes(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    let bytes = base64_decode_bytes(&s).map_err(js_err)?;
    Ok(bytes_to_js_array(&bytes, ctx))
}

fn native_decrypt_aes(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let data = arg_str(args, 0, ctx)?;
    let key = arg_str(args, 1, ctx)?;
    let mut transformation = arg_str(args, 2, ctx)?;
    if transformation.trim().is_empty() {
        transformation = "AES/ECB/PKCS5Padding".into();
    }
    let iv = arg_str(args, 3, ctx)?;
    let cipher_bytes = base64_decode_bytes(&data).map_err(js_err)?;
    let plain = aes_decrypt(&cipher_bytes, &key, &transformation, &iv).map_err(js_err)?;
    let text = String::from_utf8_lossy(&plain).into_owned();
    Ok(JsValue::from(JsString::from(text.as_str())))
}

fn native_encrypt_aes(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let data = arg_str(args, 0, ctx)?;
    let key = arg_str(args, 1, ctx)?;
    let mut transformation = arg_str(args, 2, ctx)?;
    if transformation.trim().is_empty() {
        transformation = "AES/ECB/PKCS5Padding".into();
    }
    let iv = arg_str(args, 3, ctx)?;
    let enc = aes_encrypt(data.as_bytes(), &key, &transformation, &iv).map_err(js_err)?;
    Ok(JsValue::from(JsString::from(
        base64_encode_bytes(&enc).as_str(),
    )))
}

fn native_hex_encode(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    Ok(JsValue::from(JsString::from(hex_encode(s.as_bytes()).as_str())))
}

fn native_hex_decode(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    let bytes = decode_hex(&s).ok_or_else(|| js_err("invalid hex string"))?;
    Ok(JsValue::from(JsString::from(String::from_utf8_lossy(&bytes).as_ref())))
}

fn native_hex_decode_to_bytes(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    let bytes = decode_hex(&s).ok_or_else(|| js_err("invalid hex string"))?;
    Ok(bytes_to_js_array(&bytes, ctx))
}

fn native_base64_encode_to_bytes(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let s = arg_str(args, 0, ctx)?;
    Ok(bytes_to_js_array(base64_encode_bytes(s.as_bytes()).as_bytes(), ctx))
}

fn native_aes_decrypt_to_bytes(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let data = arg_str(args, 0, ctx)?;
    let key = arg_str(args, 1, ctx)?;
    let mut transformation = arg_str(args, 2, ctx)?;
    if transformation.trim().is_empty() {
        transformation = "AES/ECB/PKCS5Padding".into();
    }
    let iv = arg_str(args, 3, ctx)?;
    let cipher_bytes = base64_decode_bytes(&data).map_err(js_err)?;
    let plain = aes_decrypt(&cipher_bytes, &key, &transformation, &iv).map_err(js_err)?;
    Ok(bytes_to_js_array(&plain, ctx))
}

fn native_bytes_to_str(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let v = args.get(0).cloned().unwrap_or_default();
    let mut bytes = Vec::new();
    if let Some(obj) = v.as_object() {
        if let Ok(len_v) = obj.get(JsString::from("length"), ctx) {
            let n = len_v.to_length(ctx).unwrap_or(0).min(16 * 1024 * 1024);
            for i in 0..n {
                if let Ok(bv) = obj.get(boa_engine::property::PropertyKey::from(i), ctx) {
                    if let Ok(num) = bv.to_number(ctx) {
                        bytes.push(num as i64 as u8);
                    }
                }
            }
        }
    }
    Ok(JsValue::from(JsString::from(String::from_utf8_lossy(&bytes).as_ref())))
}

/// Legado `java.ajax(url)`：支持直接 URL（GET）或 JSON 串 {url,method,body,headers}。返回响应正文字符串，出错返回空串。
fn native_ajax(_: &JsValue, args: &[JsValue], ctx: &mut Context) -> JsResult<JsValue> {
    let raw = arg_str(args, 0, ctx)?;
    if raw.trim().is_empty() {
        return Ok(JsValue::from(JsString::from("")));
    }
    let (url, method, body, headers) = if raw.trim_start().starts_with('{') {
        match serde_json::from_str::<serde_json::Value>(&raw) {
            Ok(v) => {
                let u = v.get("url").and_then(|x| x.as_str()).unwrap_or("").to_string();
                let m = v.get("method").and_then(|x| x.as_str()).unwrap_or("GET").to_string();
                let b = v.get("body").and_then(|x| x.as_str()).unwrap_or("").to_string();
                (u, m, b, v.get("headers").cloned())
            }
            Err(_) => (raw.clone(), "GET".into(), String::new(), None),
        }
    } else {
        (raw.clone(), "GET".into(), String::new(), None)
    };
    if url.trim().is_empty() {
        return Ok(JsValue::from(JsString::from("")));
    }
    let mut ab = ureq::AgentBuilder::new()
        .timeout(Duration::from_secs(15))
        .try_proxy_from_env(false)
        .redirects(5);
    if let Ok(p) = std::env::var("YG_PROXY") {
        if !p.trim().is_empty() {
            let px = if p.contains("://") { p.clone() } else { format!("http://{p}") };
            if let Ok(proxy) = ureq::Proxy::new(&px) {
                ab = ab.proxy(proxy);
            }
        }
    }
    let agent = ab.build();
    let mut req = if method.eq_ignore_ascii_case("POST") {
        agent.post(&url)
    } else {
        agent.get(&url)
    };
    req = req
        .set("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
        .set("Accept", "*/*");
    if let Some(h) = headers {
        if let Some(obj) = h.as_object() {
            for (k, v) in obj {
                let kl = k.to_ascii_lowercase();
                if kl == "connection" || kl == "accept-encoding" || kl == "content-length" {
                    continue;
                }
                if let Some(s) = v.as_str() {
                    req = req.set(k, s);
                }
            }
        }
    }
    let resp = if method.eq_ignore_ascii_case("POST") {
        req.send_string(&body)
    } else {
        req.call()
    };
    match resp {
        Ok(r) => {
            let mut buf = Vec::new();
            let _ = r.into_reader().take(8 * 1024 * 1024).read_to_end(&mut buf);
            if std::str::from_utf8(&buf).is_ok() {
                let text = String::from_utf8_lossy(&buf);
                Ok(JsValue::from(JsString::from(text.as_ref())))
            } else {
                let (cow, _, _) = encoding_rs::GBK.decode(&buf);
                Ok(JsValue::from(JsString::from(cow.as_ref())))
            }
        }
        Err(_) => Ok(JsValue::from(JsString::from(""))),
    }
}

fn set_native_fn(
    obj: &boa_engine::JsObject,
    name: &str,
    f: fn(&JsValue, &[JsValue], &mut Context) -> JsResult<JsValue>,
    length: usize,
    context: &mut Context,
) -> JsResult<()> {
    let func = FunctionObjectBuilder::new(&context.realm(), NativeFunction::from_fn_ptr(f))
        .name(JsString::from(name))
        .length(length)
        .build();
    obj.set(JsString::from(name), JsValue::from(func), true, context)?;
    Ok(())
}

/// 把真实 java.* 实现挂到当前 Context 的全局 `java` 对象上（覆盖 prelude/HELPERS 里的假桩）。
pub fn install_java_bridge(context: &mut Context) -> JsResult<()> {
    context.eval(Source::from_bytes(
        b"if (typeof java === 'undefined' || java === null) { var java = {}; }",
    ))?;
    let global = context.global_object();
    let java_val = global.get(JsString::from("java"), context)?;
    let java_obj = java_val
        .as_object()
        .cloned()
        .ok_or_else(|| js_err("global java is not an object"))?;

    set_native_fn(&java_obj, "md5Encode", native_md5_encode, 1, context)?;
    set_native_fn(&java_obj, "md5", native_md5_encode, 1, context)?;
    set_native_fn(&java_obj, "md5Encode16", native_md5_encode16, 1, context)?;
    set_native_fn(&java_obj, "base64Encode", native_base64_encode, 1, context)?;
    set_native_fn(&java_obj, "base64EncodeToByteArray", native_base64_encode_to_bytes, 1, context)?;
    set_native_fn(&java_obj, "base64Decode", native_base64_decode, 1, context)?;
    set_native_fn(&java_obj, "base64DecodeToByteArray", native_base64_decode_to_bytes, 1, context)?;
    set_native_fn(&java_obj, "decryptBase64", native_base64_decode_to_bytes, 1, context)?;
    set_native_fn(&java_obj, "decryptAES", native_decrypt_aes, 4, context)?;
    set_native_fn(&java_obj, "encryptAES", native_encrypt_aes, 4, context)?;
    set_native_fn(&java_obj, "aesBase64DecodeToByteArray", native_aes_decrypt_to_bytes, 4, context)?;
    set_native_fn(&java_obj, "byteArrayToString", native_bytes_to_str, 1, context)?;
    set_native_fn(&java_obj, "bytesToStr", native_bytes_to_str, 1, context)?;
    set_native_fn(&java_obj, "hexEncode", native_hex_encode, 1, context)?;
    set_native_fn(&java_obj, "hexDecode", native_hex_decode, 1, context)?;
    set_native_fn(&java_obj, "hexDecodeToByteArray", native_hex_decode_to_bytes, 1, context)?;
    set_native_fn(&java_obj, "ajax", native_ajax, 1, context)?;
    Ok(())
}

#[cfg(test)]
mod unit_tests {
    use super::*;

    #[test]
    fn md5_and_base64_vectors() {
        assert_eq!(md5_hex("abc"), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(md5_hex16("abc"), "3cd24fb0d6963f7d");
        assert_eq!(base64_encode_bytes(b"hello"), "aGVsbG8=");
        assert_eq!(base64_decode_bytes("aGVsbG8=").unwrap(), b"hello".to_vec());
        assert_eq!(base64_decode_bytes("aGVsbG8").unwrap(), b"hello".to_vec());
    }

    #[test]
    fn aes_roundtrip_and_nist_vector() {
        // NIST SP 800-38A AES-128 ECB 第一个分组
        let key_hex = "2b7e151628aed2a6abf7158809cf4f3c";
        let plain_hex = "6bc1bee22e409f96e93d7e117393172a";
        let expected = decode_hex("3ad77bb40d7a3660a89ecaf32466ef97").unwrap();
        let pt = decode_hex(plain_hex).unwrap();
        let kb = decode_hex(key_hex).unwrap();
        assert_eq!(encrypt_one_block(&kb, &pt).to_vec(), expected);
        assert_eq!(decrypt_one_block(&kb, &expected).to_vec(), pt);

        // OpenSSL 命令行实测独立对照向量（非自加密自解）：
        // echo -n 'anti-crawler-token=abc123' | openssl enc -aes-128-ecb -K 31323334353637383930616263646566
        let ecb_ct = "jdbq8uuzP5gUyusmfAo6tqENfDM+qvO53qOWj9rShtA=";
        assert_eq!(
            String::from_utf8(aes_decrypt(&base64_decode_bytes(ecb_ct).unwrap(), "1234567890abcdef", "AES/ECB/PKCS5Padding", "").unwrap()).unwrap(),
            "anti-crawler-token=abc123"
        );
        // echo -n 'anti-crawler-token=abc123' | openssl enc -aes-128-cbc -K 31323334353637383930616263646566 -iv 30313233343536373839616263646566
        let cbc_ct = "eYU/DrQ2Qr4UqOJ7fc0rDOaczDFdJjfGIx/g68XsEtw=";
        assert_eq!(
            String::from_utf8(aes_decrypt(&base64_decode_bytes(cbc_ct).unwrap(), "1234567890abcdef", "AES/CBC/PKCS5Padding", "0123456789abcdef").unwrap()).unwrap(),
            "anti-crawler-token=abc123"
        );

        for trans in ["AES/ECB/PKCS5Padding", "AES/CBC/PKCS5Padding", "AES/ECB/PKCS7Padding", "AES/CBC/PKCS7Padding"] {
            let msg = "您好，Legado 防盗链正文测试 123456";
            let ct = aes_encrypt(msg.as_bytes(), "1234567890abcdef", trans, "abcdef0123456789").unwrap();
            let pt2 = aes_decrypt(&ct, "1234567890abcdef", trans, "abcdef0123456789").unwrap();
            assert_eq!(String::from_utf8(pt2).unwrap(), msg);
        }
    }

    struct NullFetcher;
    impl crate::http::Fetcher for NullFetcher {
        fn get(&self, _url: &str, _h: &str, _c: &str) -> Result<String, String> {
            Ok(String::new())
        }
    }

    #[test]
    fn js_bridge_overrides_stubs() {
        let fetcher = NullFetcher;
        let ctx = crate::rule::RuleCtx {
            base_url: "https://example.com",
            header: "",
            book_url: "",
            book_name: "",
            chapter_url: "",
            fetcher: &fetcher,
        };
        assert_eq!(
            crate::js::eval("java.md5Encode('abc')", "", &ctx),
            "900150983cd24fb0d6963f7d28e17f72"
        );
        assert_eq!(crate::js::eval("java.base64Decode('aGVsbG8=')", "", &ctx), "hello");
        assert_eq!(
            crate::js::eval("java.md5Encode16('abc')", "", &ctx),
            "3cd24fb0d6963f7d"
        );
        assert_eq!(
            crate::js::eval(
                "java.decryptAES('jdbq8uuzP5gUyusmfAo6tqENfDM+qvO53qOWj9rShtA=', '1234567890abcdef', 'AES/ECB/PKCS5Padding', '')",
                "",
                &ctx,
            ),
            "anti-crawler-token=abc123"
        );
        assert_eq!(
            crate::js::eval(
                "java.decryptAES('eYU/DrQ2Qr4UqOJ7fc0rDOaczDFdJjfGIx/g68XsEtw=', '1234567890abcdef', 'AES/CBC/PKCS5Padding', '0123456789abcdef')",
                "",
                &ctx,
            ),
            "anti-crawler-token=abc123"
        );
        assert_eq!(
            crate::js::eval(
                "java.decryptAES(java.encryptAES('roundtrip正文', '1234567890abcdef', 'AES/ECB/PKCS5Padding', ''), '1234567890abcdef', 'AES/ECB/PKCS5Padding', '')",
                "",
                &ctx,
            ),
            "roundtrip正文"
        );
        // url 规则路径也验证（prelude 里原本 md5Encode 返回 ''）
        assert_eq!(
            crate::js::eval_url("java.md5Encode(key)", "", "abc", 1, "https://example.com", "https://example.com"),
            "900150983cd24fb0d6963f7d28e17f72"
        );
        // hexDecode / ByteArray 系列辅助函数
        assert_eq!(crate::js::eval("java.hexDecode(java.hexEncode('防盗链'))", "", &ctx), "防盗链");
        assert_eq!(
            crate::js::eval(
                "java.byteArrayToString(java.aesBase64DecodeToByteArray('eYU/DrQ2Qr4UqOJ7fc0rDOaczDFdJjfGIx/g68XsEtw=', '1234567890abcdef', 'AES/CBC/PKCS5Padding', '0123456789abcdef'))",
                "",
                &ctx,
            ),
            "anti-crawler-token=abc123"
        );
    }
}
