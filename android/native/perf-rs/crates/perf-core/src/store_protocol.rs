//! Line-protocol JSON encoding and decoding for the managed store runtime.
//! Zero external dependencies; responses are scanned without building a DOM.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum StoreErrorKind {
    Io = 0,
    State = 1,
    Argument = 2,
    Interrupted = 3,
}

#[derive(Debug)]
pub struct StoreError {
    pub message: String,
    pub kind: StoreErrorKind,
}

impl StoreError {
    pub fn new(kind: StoreErrorKind, message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
            kind,
        }
    }

    pub fn io(message: impl Into<String>) -> Self {
        Self::new(StoreErrorKind::Io, message)
    }

    pub fn state(message: impl Into<String>) -> Self {
        Self::new(StoreErrorKind::State, message)
    }

    pub fn argument(message: impl Into<String>) -> Self {
        Self::new(StoreErrorKind::Argument, message)
    }

    pub fn interrupted(message: impl Into<String>) -> Self {
        Self::new(StoreErrorKind::Interrupted, message)
    }
}

pub type StoreResult<T> = Result<T, StoreError>;

#[derive(Debug)]
pub enum ParsedResponse {
    Progress { message: String, progress: i32 },
    Final { data: Option<Vec<u8>> },
}

fn invalid_json() -> StoreError {
    StoreError::io("Invalid store response.")
}

const HEX: &[u8; 16] = b"0123456789abcdef";

fn push_json_string(out: &mut Vec<u8>, value: &str) {
    out.push(b'"');
    for character in value.chars() {
        match character {
            '"' => out.extend_from_slice(b"\\\""),
            '\\' => out.extend_from_slice(b"\\\\"),
            '\u{08}' => out.extend_from_slice(b"\\b"),
            '\u{0c}' => out.extend_from_slice(b"\\f"),
            '\n' => out.extend_from_slice(b"\\n"),
            '\r' => out.extend_from_slice(b"\\r"),
            '\t' => out.extend_from_slice(b"\\t"),
            character if (character as u32) < 0x20 => {
                let code = character as u32;
                out.extend_from_slice(&[
                    b'\\',
                    b'u',
                    b'0',
                    b'0',
                    HEX[((code >> 4) & 0x0f) as usize],
                    HEX[(code & 0x0f) as usize],
                ]);
            }
            character => {
                let mut buffer = [0u8; 4];
                out.extend_from_slice(character.encode_utf8(&mut buffer).as_bytes());
            }
        }
    }
    out.push(b'"');
}

pub fn build_transfer_params(transfer_id: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(24 + transfer_id.len());
    out.extend_from_slice(b"{\"transferId\":");
    push_json_string(&mut out, transfer_id);
    out.push(b'}');
    out
}

pub fn build_request_line(
    secret: &str,
    method: &str,
    transfer_id: Option<&str>,
    params: &[u8],
) -> Vec<u8> {
    let mut out = Vec::with_capacity(64 + params.len());
    out.extend_from_slice(b"{\"secret\":");
    push_json_string(&mut out, secret);
    out.extend_from_slice(b",\"method\":");
    push_json_string(&mut out, method);
    if let Some(transfer_id) = transfer_id {
        out.extend_from_slice(b",\"transferId\":");
        push_json_string(&mut out, transfer_id);
    }
    out.extend_from_slice(b",\"params\":");
    if params.is_empty() {
        out.extend_from_slice(b"{}");
    } else {
        out.extend_from_slice(params);
    }
    out.push(b'}');
    out
}

fn skip_ws(data: &[u8], position: &mut usize) {
    while let Some(byte) = data.get(*position) {
        if matches!(byte, b' ' | b'\t' | b'\n' | b'\r') {
            *position += 1;
        } else {
            break;
        }
    }
}

fn read_hex4(data: &[u8], position: &mut usize) -> StoreResult<u16> {
    let mut value = 0u16;
    for _ in 0..4 {
        let byte = *data.get(*position).ok_or_else(invalid_json)?;
        *position += 1;
        let digit = match byte {
            b'0'..=b'9' => byte - b'0',
            b'a'..=b'f' => byte - b'a' + 10,
            b'A'..=b'F' => byte - b'A' + 10,
            _ => return Err(invalid_json()),
        };
        value = (value << 4) | digit as u16;
    }
    Ok(value)
}

fn parse_string(data: &[u8], position: &mut usize) -> StoreResult<String> {
    if data.get(*position) != Some(&b'"') {
        return Err(invalid_json());
    }
    *position += 1;
    let mut out = Vec::new();
    loop {
        let byte = *data.get(*position).ok_or_else(invalid_json)?;
        *position += 1;
        match byte {
            b'"' => break,
            b'\\' => {
                let escape = *data.get(*position).ok_or_else(invalid_json)?;
                *position += 1;
                match escape {
                    b'"' => out.push(b'"'),
                    b'\\' => out.push(b'\\'),
                    b'/' => out.push(b'/'),
                    b'b' => out.push(0x08),
                    b'f' => out.push(0x0c),
                    b'n' => out.push(b'\n'),
                    b'r' => out.push(b'\r'),
                    b't' => out.push(b'\t'),
                    b'u' => {
                        let first = read_hex4(data, position)?;
                        let code_point = if (0xd800..=0xdbff).contains(&first) {
                            if data.get(*position) != Some(&b'\\')
                                || data.get(*position + 1) != Some(&b'u')
                            {
                                return Err(invalid_json());
                            }
                            *position += 2;
                            let second = read_hex4(data, position)?;
                            if !(0xdc00..=0xdfff).contains(&second) {
                                return Err(invalid_json());
                            }
                            0x10000 + (((first as u32 - 0xd800) << 10) | (second as u32 - 0xdc00))
                        } else if (0xdc00..=0xdfff).contains(&first) {
                            return Err(invalid_json());
                        } else {
                            first as u32
                        };
                        let character = char::from_u32(code_point).ok_or_else(invalid_json)?;
                        let mut buffer = [0u8; 4];
                        out.extend_from_slice(character.encode_utf8(&mut buffer).as_bytes());
                    }
                    _ => return Err(invalid_json()),
                }
            }
            0x00..=0x1f => return Err(invalid_json()),
            _ => out.push(byte),
        }
    }
    String::from_utf8(out).map_err(|_| invalid_json())
}

fn skip_string(data: &[u8], position: &mut usize) -> StoreResult<()> {
    if data.get(*position) != Some(&b'"') {
        return Err(invalid_json());
    }
    *position += 1;
    loop {
        let byte = *data.get(*position).ok_or_else(invalid_json)?;
        *position += 1;
        match byte {
            b'"' => return Ok(()),
            b'\\' => {
                let escape = *data.get(*position).ok_or_else(invalid_json)?;
                *position += 1;
                match escape {
                    b'"' | b'\\' | b'/' | b'b' | b'f' | b'n' | b'r' | b't' => {}
                    b'u' => {
                        read_hex4(data, position)?;
                    }
                    _ => return Err(invalid_json()),
                }
            }
            0x00..=0x1f => return Err(invalid_json()),
            _ => {}
        }
    }
}

fn expect_literal(data: &[u8], position: &mut usize, literal: &[u8]) -> StoreResult<()> {
    if data.get(*position..*position + literal.len()) != Some(literal) {
        return Err(invalid_json());
    }
    *position += literal.len();
    Ok(())
}

fn skip_number(data: &[u8], position: &mut usize) -> StoreResult<()> {
    if data.get(*position) == Some(&b'-') {
        *position += 1;
    }
    match data.get(*position) {
        Some(b'0') => {
            *position += 1;
            if matches!(data.get(*position), Some(b'0'..=b'9')) {
                return Err(invalid_json());
            }
        }
        Some(b'1'..=b'9') => {
            *position += 1;
            while matches!(data.get(*position), Some(b'0'..=b'9')) {
                *position += 1;
            }
        }
        _ => return Err(invalid_json()),
    }
    if data.get(*position) == Some(&b'.') {
        *position += 1;
        let start = *position;
        while matches!(data.get(*position), Some(b'0'..=b'9')) {
            *position += 1;
        }
        if *position == start {
            return Err(invalid_json());
        }
    }
    if matches!(data.get(*position), Some(b'e' | b'E')) {
        *position += 1;
        if matches!(data.get(*position), Some(b'+' | b'-')) {
            *position += 1;
        }
        let start = *position;
        while matches!(data.get(*position), Some(b'0'..=b'9')) {
            *position += 1;
        }
        if *position == start {
            return Err(invalid_json());
        }
    }
    Ok(())
}

fn skip_value(data: &[u8], position: &mut usize, depth: u32) -> StoreResult<usize> {
    if depth > 128 {
        return Err(invalid_json());
    }
    skip_ws(data, position);
    match *data.get(*position).ok_or_else(invalid_json)? {
        b'"' => {
            skip_string(data, position)?;
            Ok(*position)
        }
        b'{' => {
            *position += 1;
            skip_ws(data, position);
            if data.get(*position) == Some(&b'}') {
                *position += 1;
                return Ok(*position);
            }
            loop {
                skip_ws(data, position);
                skip_string(data, position)?;
                skip_ws(data, position);
                if data.get(*position) != Some(&b':') {
                    return Err(invalid_json());
                }
                *position += 1;
                skip_value(data, position, depth + 1)?;
                skip_ws(data, position);
                match data.get(*position) {
                    Some(b',') => *position += 1,
                    Some(b'}') => {
                        *position += 1;
                        return Ok(*position);
                    }
                    _ => return Err(invalid_json()),
                }
            }
        }
        b'[' => {
            *position += 1;
            skip_ws(data, position);
            if data.get(*position) == Some(&b']') {
                *position += 1;
                return Ok(*position);
            }
            loop {
                skip_value(data, position, depth + 1)?;
                skip_ws(data, position);
                match data.get(*position) {
                    Some(b',') => *position += 1,
                    Some(b']') => {
                        *position += 1;
                        return Ok(*position);
                    }
                    _ => return Err(invalid_json()),
                }
            }
        }
        b't' => {
            expect_literal(data, position, b"true")?;
            Ok(*position)
        }
        b'f' => {
            expect_literal(data, position, b"false")?;
            Ok(*position)
        }
        b'n' => {
            expect_literal(data, position, b"null")?;
            Ok(*position)
        }
        b'-' | b'0'..=b'9' => {
            skip_number(data, position)?;
            Ok(*position)
        }
        _ => Err(invalid_json()),
    }
}

fn parse_response_object(line: &[u8]) -> StoreResult<ParsedResponse> {
    let mut position = 0usize;
    skip_ws(line, &mut position);
    if line.get(position) != Some(&b'{') {
        return Err(invalid_json());
    }
    position += 1;
    skip_ws(line, &mut position);
    let mut event: Option<String> = None;
    let mut message: Option<String> = None;
    let mut progress: Option<i32> = None;
    let mut ok: Option<bool> = None;
    let mut error: Option<String> = None;
    let mut data_span: Option<(usize, usize)> = None;
    if line.get(position) == Some(&b'}') {
        position += 1;
    } else {
        loop {
            skip_ws(line, &mut position);
            let key = parse_string(line, &mut position)?;
            skip_ws(line, &mut position);
            if line.get(position) != Some(&b':') {
                return Err(invalid_json());
            }
            position += 1;
            skip_ws(line, &mut position);
            match key.as_str() {
                "event" => {
                    if line.get(position) == Some(&b'"') {
                        event = Some(parse_string(line, &mut position)?);
                    } else {
                        skip_value(line, &mut position, 0)?;
                    }
                }
                "message" => {
                    if line.get(position) == Some(&b'"') {
                        message = Some(parse_string(line, &mut position)?);
                    } else {
                        skip_value(line, &mut position, 0)?;
                    }
                }
                "error" => {
                    if line.get(position) == Some(&b'"') {
                        error = Some(parse_string(line, &mut position)?);
                    } else {
                        skip_value(line, &mut position, 0)?;
                    }
                }
                "progress" => {
                    let start = position;
                    let end = skip_value(line, &mut position, 0)?;
                    progress = std::str::from_utf8(&line[start..end])
                        .ok()
                        .and_then(|text| text.parse::<i32>().ok());
                }
                "ok" => {
                    let start = position;
                    let end = skip_value(line, &mut position, 0)?;
                    ok = Some(&line[start..end] == b"true");
                }
                "data" => {
                    let start = position;
                    let end = skip_value(line, &mut position, 0)?;
                    data_span = Some((start, end));
                }
                _ => {
                    skip_value(line, &mut position, 0)?;
                }
            }
            skip_ws(line, &mut position);
            match line.get(position) {
                Some(b',') => position += 1,
                Some(b'}') => {
                    position += 1;
                    break;
                }
                _ => return Err(invalid_json()),
            }
        }
    }
    skip_ws(line, &mut position);
    if position != line.len() {
        return Err(invalid_json());
    }
    if event.as_deref() == Some("progress") {
        return Ok(ParsedResponse::Progress {
            message: message.unwrap_or_default(),
            progress: progress.unwrap_or(-1),
        });
    }
    if ok != Some(true) {
        return Err(StoreError::state(
            error.unwrap_or_else(|| "Store operation failed.".to_string()),
        ));
    }
    Ok(ParsedResponse::Final {
        data: data_span.map(|(start, end)| line[start..end].to_vec()),
    })
}

pub fn parse_response_line(line: &[u8]) -> StoreResult<ParsedResponse> {
    parse_response_object(line)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_request_with_escaping_and_optional_transfer() {
        let line = build_request_line(
            "s\"ecret",
            "workshop.query",
            Some("transfer-id"),
            br#"{"appId":1281930}"#,
        );
        assert_eq!(
            String::from_utf8(line).unwrap(),
            r#"{"secret":"s\"ecret","method":"workshop.query","transferId":"transfer-id","params":{"appId":1281930}}"#
        );
        let no_transfer = build_request_line("secret", "status", None, b"");
        assert_eq!(
            String::from_utf8(no_transfer).unwrap(),
            r#"{"secret":"secret","method":"status","params":{}}"#
        );
    }

    #[test]
    fn parses_progress_events_with_unescaped_messages() {
        let line = br#"{"progress":42,"message":"Downloading \u2603 \"mod\"\n","event":"progress","extra":[1,{"x":true}]}"#;
        match parse_response_line(line).unwrap() {
            ParsedResponse::Progress { message, progress } => {
                assert_eq!(message, "Downloading \u{2603} \"mod\"\n");
                assert_eq!(progress, 42);
            }
            _ => panic!("expected progress"),
        }
    }

    #[test]
    fn extracts_raw_final_data_without_building_a_dom() {
        let line = br#"{"data":{"nested":{"text":"}],\""},"numbers":[1,2.5e3,-4]},"ok":true}"#;
        match parse_response_line(line).unwrap() {
            ParsedResponse::Final { data } => {
                assert_eq!(
                    String::from_utf8(data.unwrap()).unwrap(),
                    r#"{"nested":{"text":"}],\""},"numbers":[1,2.5e3,-4]}"#
                );
            }
            _ => panic!("expected final response"),
        }
        let scalar = br#"{"ok":true,"data":true}"#;
        match parse_response_line(scalar).unwrap() {
            ParsedResponse::Final { data } => {
                assert_eq!(data.unwrap(), b"true");
            }
            _ => panic!("expected final response"),
        }
    }

    #[test]
    fn reports_server_errors_and_rejects_malformed_json() {
        let error = parse_response_line(br#"{"ok":false,"error":"Sign in first."}"#).unwrap_err();
        assert_eq!(error.kind, StoreErrorKind::State);
        assert_eq!(error.message, "Sign in first.");
        assert!(parse_response_line(br#"{"ok":true,"data":}"#).is_err());
        assert!(parse_response_line(br#"{"ok":true} trailing"#).is_err());
    }
}
