use serde::Deserialize;
use std::{
    collections::HashMap,
    env,
    ffi::OsString,
    fs::File,
    io::Read,
    path::Path,
    process::{Command, ExitStatus, Stdio},
    thread,
    time::{Duration, Instant},
};
use yg_anime_engine::{
    catalog::{search, Episode, SourceConfig, MAX_CATALOG_BYTES},
    kazumi::{Registry, OFFICIAL_INDEX},
    playback::{plan, record, History, PlanOptions, PlayTarget},
};

const USAGE: &str = "usage: anime-smoke [--media-only] CONFIG QUERY SEASON EPISODE POSITION_MS\n       anime-smoke [--media-only] --merge FIRST SECOND QUERY SEASON EPISODE POSITION_MS\n       anime-smoke --kazumi-index\n       anime-smoke --kazumi-fixture FILE QUERY EPISODE POSITION_MS\nSet ANIME_FFMPEG if ffmpeg is not on PATH.";

fn main() {
    let args: Vec<_> = env::args_os().skip(1).collect();
    if let Err(error) = run_kazumi(&args).unwrap_or_else(|| run_catalog(args)) {
        eprintln!("{error}");
        std::process::exit(1);
    }
}

fn run_catalog(mut args: Vec<OsString>) -> Result<(), String> {
    let media_only = args.first().is_some_and(|arg| arg == "--media-only");
    if media_only {
        args.remove(0);
    }
    let split = if args.first().is_some_and(|arg| arg == "--merge") {
        args.remove(0);
        if args.len() != 6 {
            return Err(USAGE.into());
        }
        Some(args.remove(1))
    } else {
        None
    };
    match args.as_slice() {
        [config, query, season, episode, position] => {
            match (
                query.to_str(),
                season.to_str().and_then(|v| v.parse().ok()),
                episode.to_str().and_then(|v| v.parse().ok()),
                position.to_str().and_then(|v| v.parse().ok()),
            ) {
                (Some(query), Some(season), Some(episode), Some(position))
                    if season > 0 && episode > 0 && position > 0 =>
                {
                    run(
                        Path::new(config),
                        split.as_deref().map(Path::new),
                        query,
                        season,
                        episode,
                        position,
                        media_only,
                    )
                }
                _ => Err(USAGE.into()),
            }
        }
        _ => Err(USAGE.into()),
    }
}

fn run_kazumi(args: &[OsString]) -> Option<Result<(), String>> {
    match args.first()?.to_str()? {
        "--kazumi-index" if args.len() == 1 => Some(official_index()),
        "--kazumi-fixture" => Some(match args {
            [_, fixture, query, episode, position] => match (
                query.to_str(),
                episode.to_str().and_then(|v| v.parse().ok()),
                position.to_str().and_then(|v| v.parse().ok()),
            ) {
                (Some(query), Some(number), Some(position)) if number > 0 && position > 0 => {
                    kazumi_fixture(Path::new(fixture), query, number, position)
                }
                _ => Err(USAGE.into()),
            },
            _ => Err(USAGE.into()),
        }),
        _ => None,
    }
}

fn official_index() -> Result<(), String> {
    let registry = Registry::default();
    let preview = registry.preview(OFFICIAL_INDEX)?;
    if !preview.repository.official
        || preview.items.is_empty()
        || !registry.summary().installed.is_empty()
    {
        return Err("kazumi_official_index_empty_or_invalid".into());
    }
    let unchecked = preview
        .items
        .iter()
        .filter(|item| item.use_native_player && !item.anti_crawler_enabled)
        .count();
    println!("KAZUMI OFFICIAL INDEX PASS: entries={} awaiting_rule_validation={unchecked} preinstalled=0", preview.items.len());
    Ok(())
}

#[derive(Deserialize)]
struct KazumiFixture {
    index_url: String,
    rule_name: String,
    responses: HashMap<String, String>,
}

fn kazumi_fixture(path: &Path, query: &str, number: u32, position: u64) -> Result<(), String> {
    let fixture: KazumiFixture =
        serde_json::from_str(read_config(path)?.trim_start_matches('\u{feff}'))
            .map_err(|_| "kazumi_invalid_fixture")?;
    let load = |url: &url::Url| {
        fixture
            .responses
            .get(url.as_str())
            .map(|body| body.as_bytes().to_vec())
            .ok_or_else(|| "kazumi_fixture_response_missing".to_owned())
    };
    let mut registry = Registry::default();
    let preview = registry.add_repository_with(&fixture.index_url, load)?;
    let item = preview
        .items
        .iter()
        .find(|item| item.name == fixture.rule_name)
        .ok_or("kazumi_fixture_rule_not_found")?;
    let installed = registry.install_with(&preview.repository.url, item, load)?;
    if !installed.enabled || registry.summary().installed.len() != 1 {
        return Err("kazumi_fixture_install_failed".into());
    }
    let registry: Registry =
        serde_json::from_value(serde_json::to_value(registry).map_err(|_| "kazumi_fixture_state")?)
            .map_err(|_| "kazumi_fixture_state")?;
    registry.validate()?;
    let search = registry.search_with(query, load)?;
    let [show] = search.shows.as_slice() else {
        return Err("kazumi_fixture_show_count".into());
    };
    let details = registry.locate_show_with(&show.key, load)?;
    let episode = details
        .shows
        .first()
        .and_then(|show| show.episodes.iter().find(|ep| ep.number == number))
        .ok_or("kazumi_fixture_episode_not_found")?;
    let resolved = registry.resolve_with(episode.clone(), load)?;
    let mut history = History::default();
    let initial = plan(&resolved, &history, &Default::default())?;
    decode(&initial, position)?;
    record(&mut history, &resolved, &initial.source_id, position)?;
    let reopened = registry.locate_episode_with(&episode.key, load)?;
    let episode = reopened
        .shows
        .into_iter()
        .flat_map(|show| show.episodes)
        .find(|ep| ep.key == episode.key)
        .ok_or("kazumi_fixture_episode_reopen_failed")?;
    let resolved = registry.resolve_with(episode, load)?;
    let resumed = plan(&resolved, &history, &Default::default())?;
    if !same_position(&resolved, &resumed, position) || resumed.source_id != initial.source_id {
        return Err("kazumi_fixture_resume_mismatch".into());
    }
    let frame = decode(&resumed, position)?;
    println!("KAZUMI CONTROLLED DECODE PASS: preview={} installed=1 shows=1 episode={number} requested_ms={position} decoded_pts_ms={}", preview.items.len(), frame.at_ms);
    Ok(())
}

fn read_config(path: &Path) -> Result<String, String> {
    let mut json = String::new();
    File::open(path)
        .map_err(|_| "config_open_failed")?
        .take(MAX_CATALOG_BYTES as u64 + 4)
        .read_to_string(&mut json)
        .map_err(|_| "config_read_failed")?;
    Ok(json)
}

fn run(
    config_path: &Path,
    second_path: Option<&Path>,
    query: &str,
    season: u16,
    number: u32,
    position: u64,
    media_only: bool,
) -> Result<(), String> {
    let first = SourceConfig::import(None, &read_config(config_path)?)?;
    let config = if let Some(path) = second_path {
        let incoming = read_config(path)?;
        let second = SourceConfig::import(None, &incoming)?;
        if first.source_count() != 1 || second.source_count() != 1 {
            return Err("split_import_requires_one_source_per_file".into());
        }
        let merged = SourceConfig::import(Some(&first), &incoming)?;
        if merged.source_count() != 2 {
            return Err("second_import_must_add_a_distinct_source".into());
        }
        println!("first_import_sources=1 second_import_sources=2");
        merged
    } else {
        first
    };
    if !media_only {
        config.verify_two_remote_catalogs()?;
    }
    let report = search(&config, query)?;
    if report.available_sources.len() != 2 {
        for problem in report.problems {
            eprintln!("source={} error={}", problem.source_id, problem.code);
        }
        return Err("both_sources_must_search_successfully".into());
    }
    let mut shows = report.shows.iter().filter(|show| show.season == season);
    let show = shows.next().ok_or("requested_season_not_found")?;
    if shows.next().is_some() {
        return Err("ambiguous_show_use_a_more_specific_query".into());
    }
    let mut episodes = show
        .episodes
        .iter()
        .filter(|episode| episode.number == number);
    let episode = episodes.next().ok_or("requested_episode_not_found")?;
    if episodes.next().is_some() || episode.variants.len() != 2 || !episode.key.starts_with("id:") {
        return Err("requested_episode_has_no_unique_two_source_match".into());
    }

    let mut history = History::default();
    let first = plan(episode, &history, &Default::default())?;
    let second = plan(
        episode,
        &history,
        &PlanOptions {
            failed_sources: vec![first.source_id.clone()],
            ..Default::default()
        },
    )?;
    if first.source_id == second.source_id || first.media_url == second.media_url {
        return Err("both_sources_must_have_distinct_media_candidates".into());
    }
    let primary = decode(&first, position)?;
    let alternate = decode(&second, position)?;
    if primary.duration_ms.abs_diff(alternate.duration_ms) > 1_000 {
        return Err("source_durations_do_not_match".into());
    }

    record(&mut history, episode, &first.source_id, position)?;
    let resumed = plan(episode, &history, &Default::default())?;
    if resumed.source_id != first.source_id || !same_position(episode, &resumed, position) {
        return Err("incorrect_preferred_source_or_resume".into());
    }
    let blocked = run_decoder(decode_command(&resumed, false), &first.source_id)?;
    if blocked.status.success()
        || !String::from_utf8_lossy(&blocked.stderr).contains("Protocol 'https' not on whitelist")
    {
        return Err("primary_source_failure_did_not_reproduce".into());
    }
    println!(
        "source={} playback_blocked_by_local_decoder",
        first.source_id
    );
    let fallback = plan(
        episode,
        &history,
        &PlanOptions {
            failed_sources: vec![first.source_id.clone()],
            position_ms: Some(position),
            ..Default::default()
        },
    )?;
    if fallback.source_id != second.source_id || !same_position(episode, &fallback, position) {
        return Err("incorrect_fallback_episode_or_resume".into());
    }
    let frame = decode(&fallback, position)?;
    println!(
        "fallback: failed_source={} next_source={} episode={} requested_ms={} decoded_pts_ms={}",
        first.source_id,
        fallback.source_id,
        fallback.episode_key,
        fallback.position_ms,
        frame.at_ms
    );
    println!(
        "{}: season={} episode={} initial_frames=2 resume_frame=1",
        if media_only {
            "MEDIA-ONLY PASS (not a live catalog gate)"
        } else {
            "LIVE CATALOG GATE PASS"
        },
        season,
        number
    );
    Ok(())
}

fn same_position(episode: &Episode, target: &PlayTarget, position: u64) -> bool {
    target.episode_key == episode.key && target.position_ms == position
}

struct DecodedFrame {
    width: u32,
    height: u32,
    at_ms: u64,
}

struct VideoEvidence {
    duration_ms: u64,
    at_ms: u64,
}

fn decode(target: &PlayTarget, required_position: u64) -> Result<VideoEvidence, String> {
    let source = &target.source_id;
    let output = run_decoder(decode_command(target, true), source)?;
    if !output.status.success() {
        return Err(format!(
            "source={source} ffmpeg_failed exit={:?}",
            output.status.code()
        ));
    }
    let frame =
        parse_frame(&output.stdout).ok_or_else(|| format!("source={source} no_frame_decoded"))?;
    let (codec, duration_ms) = input_metadata(&output.stderr)
        .ok_or_else(|| format!("source={source} input_metadata_missing"))?;
    if duration_ms <= required_position {
        return Err(format!("source={source} seek_past_end"));
    }
    if frame.at_ms.abs_diff(target.position_ms) > 500 {
        return Err(format!(
            "source={source} seek_mismatch requested_ms={} decoded_pts_ms={}",
            target.position_ms, frame.at_ms
        ));
    }
    println!(
        "source={source} video={codec} {}x{} duration_ms={duration_ms} decoded_pts_ms={}",
        frame.width, frame.height, frame.at_ms
    );
    Ok(VideoEvidence {
        duration_ms,
        at_ms: frame.at_ms,
    })
}

fn decode_command(target: &PlayTarget, allow_https: bool) -> Command {
    let mut command = Command::new(env::var_os("ANIME_FFMPEG").unwrap_or_else(|| "ffmpeg".into()));
    // Keep source timestamps so the actual frame PTS proves the seek was honored.
    command.args([
        "-nostdin",
        "-hide_banner",
        "-v",
        "info",
        "-xerror",
        "-copyts",
    ]);
    command.args([
        "-protocol_whitelist",
        if allow_https {
            "https,tls,tcp,httpproxy"
        } else {
            "tls,tcp,httpproxy"
        },
        "-tls_verify",
        "1",
        "-rw_timeout",
        "8000000",
        "-f",
        "mov",
    ]);
    if target.position_ms != 0 {
        let seek = format!(
            "{}.{:03}",
            target.position_ms / 1000,
            target.position_ms % 1000
        );
        command.args(["-ss", &seek]);
    }
    command.args([
        "-i",
        &target.media_url,
        "-map",
        "0:V:0",
        "-an",
        "-frames:v",
        "1",
        "-f",
        "framemd5",
        "pipe:1",
    ]);
    command
}

fn parse_frame(output: &[u8]) -> Option<DecodedFrame> {
    let text = std::str::from_utf8(output).ok()?;
    let (width, height) = text
        .lines()
        .find_map(|line| line.strip_prefix("#dimensions 0: "))?
        .split_once('x')?;
    let (width, height) = (width.parse::<u32>().ok()?, height.parse::<u32>().ok()?);
    let (numerator, denominator) = text
        .lines()
        .find_map(|line| line.strip_prefix("#tb 0: "))?
        .split_once('/')?;
    let (numerator, denominator) = (
        numerator.parse::<u64>().ok()?,
        denominator.parse::<u64>().ok()?,
    );
    if width == 0 || height == 0 || numerator == 0 || denominator == 0 {
        return None;
    }
    text.lines()
        .filter(|line| !line.starts_with('#'))
        .find_map(|line| {
            let fields: Vec<_> = line.split(',').map(str::trim).collect();
            if fields.len() != 6
                || fields[0] != "0"
                || fields[4].parse::<u64>().ok()? == 0
                || fields[5].len() != 32
                || !fields[5].bytes().all(|c| c.is_ascii_hexdigit())
            {
                return None;
            }
            let pts = u128::from(fields[2].parse::<u64>().ok()?);
            let at_ms = u64::try_from(
                pts.checked_mul(u128::from(numerator))?.checked_mul(1000)?
                    / u128::from(denominator),
            )
            .ok()?;
            Some(DecodedFrame {
                width,
                height,
                at_ms,
            })
        })
}

fn input_metadata(stderr: &[u8]) -> Option<(String, u64)> {
    let stderr = String::from_utf8_lossy(stderr);
    let mut lines = stderr
        .lines()
        .skip_while(|line| !line.starts_with("Input #"));
    lines.next()?;
    let mut codec = None;
    let mut duration = None;
    for line in lines
        .take_while(|line| !line.starts_with("Stream mapping:") && !line.starts_with("Output #"))
    {
        let line = line.trim_start();
        if let Some(value) = line
            .strip_prefix("Duration: ")
            .and_then(|value| value.split(',').next())
        {
            duration = parse_duration(value);
        }
        if codec.is_none() && line.starts_with("Stream #") {
            codec = line
                .split_once(": Video: ")
                .and_then(|(_, video)| video.split(|c: char| c.is_whitespace() || c == ',').next())
                .filter(|name| {
                    !name.is_empty() && name.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
                });
        }
    }
    Some((codec?.to_owned(), duration?))
}

fn parse_duration(value: &str) -> Option<u64> {
    let (hours, rest) = value.split_once(':')?;
    let (minutes, seconds) = rest.split_once(':')?;
    let minutes = minutes.parse::<u64>().ok()?;
    let seconds = seconds.parse::<f64>().ok()?;
    if minutes >= 60 || !(0.0..60.0).contains(&seconds) {
        return None;
    }
    hours
        .parse::<u64>()
        .ok()?
        .checked_mul(3_600_000)?
        .checked_add(minutes * 60_000 + (seconds * 1000.0).round() as u64)
}

struct DecoderOutput {
    status: ExitStatus,
    stdout: Vec<u8>,
    stderr: Vec<u8>,
}

fn read_limited(mut input: impl Read) -> std::io::Result<Vec<u8>> {
    let mut output = Vec::new();
    input.by_ref().take(128 * 1024).read_to_end(&mut output)?;
    std::io::copy(&mut input, &mut std::io::sink())?;
    Ok(output)
}

fn run_decoder(mut command: Command, source_id: &str) -> Result<DecoderOutput, String> {
    let mut child = command
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|_| "ffmpeg_start_failed (check installation or ANIME_FFMPEG)")?;
    let stdout = child.stdout.take().ok_or("decoder_output_unavailable")?;
    let stderr = child.stderr.take().ok_or("decoder_output_unavailable")?;
    let read_stdout = thread::spawn(move || read_limited(stdout));
    let read_stderr = thread::spawn(move || read_limited(stderr));
    let start = Instant::now();
    let status = loop {
        match child.try_wait() {
            Ok(Some(status)) => break Ok(status),
            Ok(None) if start.elapsed() < Duration::from_secs(35) => {
                thread::sleep(Duration::from_millis(30))
            }
            status => {
                let _ = child.kill();
                let _ = child.wait();
                break Err(if status.is_err() {
                    "decoder_wait_failed"
                } else {
                    "decoder_timeout"
                });
            }
        }
    };
    let stdout = read_stdout.join();
    let stderr = read_stderr.join();
    let status = status.map_err(|e| format!("source={source_id} ffmpeg: {e}"))?;
    Ok(DecoderOutput {
        status,
        stdout: stdout
            .ok()
            .and_then(Result::ok)
            .ok_or("decoder_output_failed")?,
        stderr: stderr
            .ok()
            .and_then(Result::ok)
            .ok_or("decoder_output_failed")?,
    })
}

#[cfg(test)]
mod tests {
    #[test]
    fn reports_the_decoded_timestamp_and_dimensions() {
        let frame = super::parse_frame(b"#tb 0: 1/24\n#dimensions 0: 1280x720\n0, 1440, 1440, 1, 1382400, 33ae6cf380b5fac18841971f7c79a615\n").unwrap();
        assert_eq!(
            (frame.width, frame.height, frame.at_ms),
            (1280, 720, 60_000)
        );
        assert_eq!(super::input_metadata(b"Input #0, mov, from 'clip':\n  Duration: 00:02:30.16, start: 0.000, bitrate: 1400 kb/s\n    Stream #0:0(und): Video: h264 (High)\n"), Some(("h264".to_owned(), 150_160)));
    }

    #[test]
    fn a_header_or_zero_sized_packet_is_not_a_decoded_frame() {
        assert!(super::parse_frame(b"#tb 0: 1/24\n#dimensions 0: 1280x720\n").is_none());
        assert!(super::parse_frame(b"#tb 0: 1/24\n#dimensions 0: 1280x720\n0, 0, 0, 1, 0, 9ac142624a198317bf51b0c9cadfc774\n").is_none());
    }
}
