//! JavaScript 规则求值 —— 基于 boa_engine（纯 Rust JS 引擎，可交叉编译到 Android）。
//! 提供最小可用运行时：
//!   - 变量 result（当前页 HTML/JSON 文本，列表模式下为上一步元素字符串数组）、baseUrl、book、chapter
//!   - java.* 桥接：getString/timeFormat/put/get + crypto.rs 真实 md5/base64/AES/ajax 等

use crate::rule::RuleCtx;
use boa_engine::string::JsString;
use boa_engine::{Context, JsValue, Source};

/// Legado 的 java.* 桥接里最常用的几个纯本地函数。
const HELPERS: &str = r#"
var __ygVar = {};
function __ygJsonPath(o, p) {
  try {
    p = String(p || '').trim();
    if (p.indexOf('$..') === 0) {
      var key = p.slice(3), acc = [];
      (function walk(x) {
        if (x && typeof x === 'object') {
          for (var k in x) {
            if (k === key) acc.push(x[k]);
            walk(x[k]);
          }
        }
      })(o);
      return acc.length ? acc[0] : '';
    }
    var parts = p.replace(/^\$\.?/, '').split('.');
    var cur = o;
    for (var i = 0; i < parts.length; i++) {
      var seg = parts[i];
      if (!seg) continue;
      var m = seg.match(/^(.+?)\[(\d+)\]$/);
      if (m) { cur = cur ? cur[m[1]] : undefined; cur = cur ? cur[+m[2]] : undefined; }
      else cur = cur ? cur[seg] : undefined;
      if (cur === undefined || cur === null) return '';
    }
    return typeof cur === 'object' ? JSON.stringify(cur) : cur;
  } catch (e) { return ''; }
}
if (typeof java === 'undefined' || java === null) { var java = {}; }
java.getString = function (rule) {
  var r = String(rule || '');
  if (r.charAt(0) !== '$') return '';
  var o;
  try { o = JSON.parse(result); } catch (e) { return ''; }
  var v = __ygJsonPath(o, r);
  return (v === undefined || v === null) ? '' : String(v);
};
java.timeFormat = function (ts) {
  try {
    var d = new Date(Number(ts));
    if (isNaN(d.getTime())) return '';
    var pad = function (n) { return n < 10 ? '0' + n : '' + n; };
    return d.getFullYear() + '/' + pad(d.getMonth() + 1) + '/' + pad(d.getDate()) +
      ' ' + pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds());
  } catch (e) { return ''; }
};
java.put = function (k, v) { __ygVar[String(k)] = v; };
java.get = function (k) { var v = __ygVar[String(k)]; return v === undefined || v === null ? '' : v; };
java.getStringVariable = function (k) { return __ygVar[String(k)] || ''; };
java.putStringVariable = function (k, v) { __ygVar[String(k)] = v; };
java.encodeURI = function (s) { return encodeURIComponent(String(s)); };
java.encodeURIComponent = function (s) { return encodeURIComponent(String(s)); };
"#;

/// 构建带完整宿主环境的 Boa Context 并执行 JS，返回原始 JsValue。
fn run_js(js: &str, result_js: &str, ctx: &RuleCtx) -> Option<(Context, JsValue)> {
    let mut context = Context::default();
    let prelude = format!(
        "var result = {result_js};\n\
         var baseUrl = {};\n\
         var book = {{\"bookUrl\":{},\"name\":{},\
            getVariable: function(k){{ return ''; }},\
            putVariable: function(k,v){{ }}}};\n\
         var chapter = {{\"url\":{}}};\n\
         if (typeof source === 'undefined') {{ var source = {{\"url\":{},\"key\":{}}}; }}\n\
         var java = {{ log: function(){{}},\
            getVariable: function(k){{ return ''; }}, putVariable: function(k,v){{ }} }};\n",
        serde_json::to_string(ctx.base_url).unwrap_or_else(|_| "\"\"".into()),
        serde_json::to_string(ctx.book_url).unwrap_or_else(|_| "\"\"".into()),
        serde_json::to_string(ctx.book_name).unwrap_or_else(|_| "\"\"".into()),
        serde_json::to_string(ctx.chapter_url).unwrap_or_else(|_| "\"\"".into()),
        serde_json::to_string(ctx.base_url).unwrap_or_else(|_| "\"\"".into()),
        serde_json::to_string(ctx.base_url).unwrap_or_else(|_| "\"\"".into()),
    );
    context.eval(Source::from_bytes(prelude.as_bytes())).ok()?;
    let _ = context.eval(Source::from_bytes(HELPERS.as_bytes()));
    let _ = crate::crypto::install_java_bridge(&mut context);

    // 对齐 Legado JS 习惯：
    // 1) 单表达式 `result.filter(...)` -> IIFE return (expr)
    // 2) 多语句赋值 `result = [...]` 或末尾裸表达式 -> 跑完语句块回读 result / 返回值
    // 3) 带显式 return 的语句块
    let candidates = [
        js.to_string(),
        format!("(function(){{ return (\n{js}\n) }})()"),
        format!("(function(){{\n{js}\n; return result }})()"),
        format!("(function(){{\n{js}\n}})()"),
    ];
    for (i, wrapped) in candidates.iter().enumerate() {
        if let Ok(val) = context.eval(Source::from_bytes(wrapped.as_bytes())) {
            if i == 0 && val.is_undefined() {
                continue;
            }
            if !(val.is_null() || val.is_undefined()) || i == 0 {
                if i == 0 || !js_value_to_string(&mut context, &val).is_empty() || i >= 3 {
                    return Some((context, val));
                }
            }
        }
    }
    None
}

fn js_value_to_string(context: &mut Context, val: &JsValue) -> String {
    if val.is_null() || val.is_undefined() {
        return String::new();
    }
    if let Some(s) = val.as_string() {
        return s.to_std_string_escaped();
    }
    if val.is_object() {
        if let Some(obj) = val.as_object() {
            let _ = context.global_object().set(JsString::from("__ygTmp"), JsValue::from(obj.clone()), true, context);
        }
        if let Ok(v) = context.eval(Source::from_bytes(b"JSON.stringify(__ygTmp)")) {
            if let Ok(s) = v.to_string(context) {
                let out = s.to_std_string_escaped();
                if out != "undefined" {
                    return out;
                }
            }
        }
    }
    match val.to_string(context) {
        Ok(s) => {
            let out = s.to_std_string_escaped();
            if out != "undefined" && out != "null" { out } else { String::new() }
        }
        Err(_) => String::new(),
    }
}

pub fn eval(js: &str, raw: &str, ctx: &RuleCtx) -> String {
    let lit = serde_json::to_string(raw).unwrap_or_else(|_| "\"\"".into());
    match run_js(js, &lit, ctx) {
        Some((mut context, val)) => {
            if val.is_null() || val.is_undefined() {
                raw.to_string()
            } else {
                js_value_to_string(&mut context, &val)
            }
        }
        None => String::new(),
    }
}

/// 列表模式的 JS 求值（用于 chapterList / bookList / ruleContent 等返回数组的规则）。
/// `values` 为上一步结果集：0 个时传空数组，1 个时传原字符串（兼容 `JSON.parse(result)` / `result.match(...)`），
/// 多个时传 JS 字符串数组（兼容 `result.map(...)`）。
/// JS 返回数组时每个元素转成一个列表项（对象用 JSON.stringify）；返回标量时作为单个列表项。
/// JS 抛异常无法求值时返回 None，由调用方保留上一步结果优雅降级。
pub fn eval_list(js: &str, values: &[String], ctx: &RuleCtx) -> Option<Vec<String>> {
    let result_js = if values.len() == 1 {
        serde_json::to_string(&values[0]).unwrap_or_else(|_| "\"\"".into())
    } else {
        serde_json::to_string(values).unwrap_or_else(|_| "[]".into())
    };
    let (mut context, val) = run_js(js, &result_js, ctx)?;
    if val.is_null() || val.is_undefined() {
        return None;
    }
    if let Some(obj) = val.as_object() {
        if obj.is_array() {
            let len = obj
                .get(JsString::from("length"), &mut context)
                .ok()
                .and_then(|v| v.to_length(&mut context).ok())
                .unwrap_or(0)
                .min(200_000);
            let mut out = Vec::new();
            for i in 0..len {
                if let Ok(item) = obj.get(i, &mut context) {
                    let s = js_value_to_string(&mut context, &item);
                    if !s.trim().is_empty() {
                        out.push(s);
                    }
                }
            }
            return Some(out);
        }
    }
    let s = js_value_to_string(&mut context, &val);
    if s.trim().is_empty() {
        None
    } else {
        Some(vec![s])
    }
}

/// URL 规则专用求值：给 searchUrl / exploreUrl 里的 <js>/@js:/{{...}} 段求值。
pub fn eval_url(
    script: &str,
    result: &str,
    key: &str,
    page: i64,
    source_key: &str,
    base_url: &str,
) -> String {
    let mut context = Context::default();
    let j = |s: &str| serde_json::to_string(s).unwrap_or_else(|_| "\"\"".into());
    let prelude = format!(
        "var result = {};\n\
         var key = {};\n\
         var page = {};\n\
         var baseUrl = {};\n\
         var sourceUrl = {};\n\
         var source = {{\"url\":{},\"key\":{},\"bookSourceComment\":\"\",\"getKey\": function(){{ return {}; }},\
            \"getString\": function(k){{ return ''; }},\
            \"put\": function(k,v){{ }},\
            \"getVariable\": function(k){{ return ''; }},\
            \"putVariable\": function(k,v){{ }} }};\n\
         var java = {{\
            \"log\": function(){{ }},\
            \"getVariable\": function(k){{ return ''; }},\
            \"putVariable\": function(k,v){{ }},\
            \"encodeURI\": function(s){{ return encodeURIComponent(s); }},\
            \"encodeURIComponent\": function(s){{ return encodeURIComponent(s); }},\
            \"s2t\": function(s){{ return s; }},\
            \"removeCookie\": function(){{ }},\
            \"put\": function(){{ }} }};\n\
         var cookie = {{\"removeCookie\": function(){{ }}, \"getCookie\": function(){{ return ''; }}}};\n\
         var cache = {{\"get\": function(){{ return ''; }}, \"put\": function(){{ }}}};\n",
        j(result),
        j(key),
        page,
        j(base_url),
        j(source_key),
        j(source_key),
        j(source_key),
        j(source_key),
    );
    if context.eval(Source::from_bytes(prelude.as_bytes())).is_err() {
        return String::new();
    }
    let _ = context.eval(Source::from_bytes(HELPERS.as_bytes()));
    let _ = crate::crypto::install_java_bridge(&mut context);
    let candidates = [
        script.to_string(),
        format!("(function(){{ return ({}) }})()", script),
        format!("(function(){{ {} ; return result }})()", script),
        format!("(function(){{ {} }})()", script),
    ];
    for wrapped in &candidates {
        if let Ok(val) = context.eval(Source::from_bytes(wrapped.as_bytes())) {
            if let Ok(s) = val.to_string(&mut context) {
                let out = s.to_std_string_escaped();
                if out != "undefined" && out != "null" && !out.is_empty() {
                    return out;
                }
            }
        }
    }
    String::new()
}
