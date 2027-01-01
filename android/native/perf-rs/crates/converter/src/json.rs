//! Minimal, dependency-free JSON parser with strict depth and size bounds.

use crate::{require, ConvResult};

const MAX_DEPTH: usize = 64;

#[derive(Debug, Clone, PartialEq)]
pub enum JsonValue {
    Null,
    Bool(bool),
    Number(f64),
    String(String),
    Array(Vec<JsonValue>),
    Object(Vec<(String, JsonValue)>),
}

impl JsonValue {
    pub fn get(&self, key: &str) -> Option<&JsonValue> {
        match self {
            // Last duplicate wins, matching org.json.JSONObject's map storage.
            JsonValue::Object(entries) => {
                entries.iter().rev().find(|(k, _)| k == key).map(|(_, v)| v)
            }
            _ => None,
        }
    }

    pub fn as_str(&self) -> Option<&str> {
        match self {
            JsonValue::String(s) => Some(s.as_str()),
            _ => None,
        }
    }

    pub fn as_array(&self) -> Option<&[JsonValue]> {
        match self {
            JsonValue::Array(items) => Some(items.as_slice()),
            _ => None,
        }
    }

    pub fn as_object(&self) -> Option<&[(String, JsonValue)]> {
        match self {
            JsonValue::Object(entries) => Some(entries.as_slice()),
            _ => None,
        }
    }

    pub fn as_i32(&self) -> Option<i32> {
        match self {
            JsonValue::Number(n)
                if n.is_finite()
                    && n.fract() == 0.0
                    && *n >= i32::MIN as f64
                    && *n <= i32::MAX as f64 =>
            {
                Some(*n as i32)
            }
            _ => None,
        }
    }

    pub fn as_u64(&self) -> Option<u64> {
        match self {
            JsonValue::Number(n)
                if n.is_finite() && n.fract() == 0.0 && *n >= 0.0 && *n <= u64::MAX as f64 =>
            {
                Some(*n as u64)
            }
            _ => None,
        }
    }

    pub fn as_f64(&self) -> Option<f64> {
        match self {
            JsonValue::Number(n) if n.is_finite() => Some(*n),
            _ => None,
        }
    }

    /// Mirrors org.json.JSONObject.optBoolean(key) defaults.
    pub fn opt_bool(&self, key: &str) -> bool {
        match self.get(key) {
            Some(JsonValue::Bool(value)) => *value,
            Some(JsonValue::String(value)) => value.eq_ignore_ascii_case("true"),
            _ => false,
        }
    }

    pub fn require_object(&self, field: &str) -> ConvResult<&[(String, JsonValue)]> {
        self.as_object()
            .ok_or_else(|| format!("Expected JSON object for {field}"))
    }
}

pub fn object_string(value: &JsonValue, key: &str) -> ConvResult<String> {
    value
        .get(key)
        .and_then(JsonValue::as_str)
        .map(str::to_string)
        .ok_or_else(|| format!("Missing JSON string field: {key}"))
}

pub fn unique_object_keys(entries: &[(String, JsonValue)]) -> Vec<String> {
    let mut seen = std::collections::HashSet::with_capacity(entries.len());
    let mut keys = Vec::with_capacity(entries.len());
    for (key, _) in entries {
        if seen.insert(key.as_str()) {
            keys.push(key.clone());
        }
    }
    keys
}

pub fn parse_json(input: &[u8]) -> ConvResult<JsonValue> {
    let text =
        std::str::from_utf8(input).map_err(|_| "JSON input is not valid UTF-8".to_string())?;
    let mut parser = Parser {
        text: text.as_bytes(),
        pos: 0,
    };
    parser.skip_ws();
    let value = parser.parse_value(0)?;
    parser.skip_ws();
    require(
        parser.pos == parser.text.len(),
        "Trailing data after JSON value",
    )?;
    Ok(value)
}

struct Parser<'a> {
    text: &'a [u8],
    pos: usize,
}

impl<'a> Parser<'a> {
    fn skip_ws(&mut self) {
        while self.pos < self.text.len() {
            match self.text[self.pos] {
                b' ' | b'\t' | b'\n' | b'\r' => self.pos += 1,
                _ => break,
            }
        }
    }

    fn peek(&self) -> Option<u8> {
        self.text.get(self.pos).copied()
    }

    fn expect(&mut self, expected: u8) -> ConvResult<()> {
        if self.peek() == Some(expected) {
            self.pos += 1;
            Ok(())
        } else {
            Err(format!("Expected '{}' in JSON", expected as char))
        }
    }

    fn parse_value(&mut self, depth: usize) -> ConvResult<JsonValue> {
        require(depth <= MAX_DEPTH, "JSON nesting depth limit exceeded")?;
        self.skip_ws();
        match self.peek() {
            Some(b'{') => self.parse_object(depth + 1),
            Some(b'[') => self.parse_array(depth + 1),
            Some(b'"') => self.parse_string().map(JsonValue::String),
            Some(b't') => self.parse_literal(b"true", JsonValue::Bool(true)),
            Some(b'f') => self.parse_literal(b"false", JsonValue::Bool(false)),
            Some(b'n') => self.parse_literal(b"null", JsonValue::Null),
            Some(b'-') | Some(b'0'..=b'9') => self.parse_number(),
            _ => Err("Unexpected character in JSON".to_string()),
        }
    }

    fn parse_literal(&mut self, literal: &[u8], value: JsonValue) -> ConvResult<JsonValue> {
        require(
            self.text.len() >= self.pos + literal.len()
                && &self.text[self.pos..self.pos + literal.len()] == literal,
            "Invalid JSON literal",
        )?;
        self.pos += literal.len();
        Ok(value)
    }

    fn parse_object(&mut self, depth: usize) -> ConvResult<JsonValue> {
        self.expect(b'{')?;
        self.skip_ws();
        let mut entries = Vec::new();
        if self.peek() == Some(b'}') {
            self.pos += 1;
            return Ok(JsonValue::Object(entries));
        }
        loop {
            self.skip_ws();
            let key = self.parse_string()?;
            self.skip_ws();
            self.expect(b':')?;
            let value = self.parse_value(depth)?;
            entries.push((key, value));
            self.skip_ws();
            match self.peek() {
                Some(b',') => {
                    self.pos += 1;
                }
                Some(b'}') => {
                    self.pos += 1;
                    return Ok(JsonValue::Object(entries));
                }
                _ => return Err("Expected ',' or '}' in JSON object".to_string()),
            }
        }
    }

    fn parse_array(&mut self, depth: usize) -> ConvResult<JsonValue> {
        self.expect(b'[')?;
        self.skip_ws();
        let mut items = Vec::new();
        if self.peek() == Some(b']') {
            self.pos += 1;
            return Ok(JsonValue::Array(items));
        }
        loop {
            items.push(self.parse_value(depth)?);
            self.skip_ws();
            match self.peek() {
                Some(b',') => {
                    self.pos += 1;
                }
                Some(b']') => {
                    self.pos += 1;
                    return Ok(JsonValue::Array(items));
                }
                _ => return Err("Expected ',' or ']' in JSON array".to_string()),
            }
        }
    }

    fn hex4(&mut self) -> ConvResult<u32> {
        require(
            self.pos + 4 <= self.text.len(),
            "Truncated JSON unicode escape",
        )?;
        let mut value = 0u32;
        for i in 0..4 {
            let digit = match self.text[self.pos + i] {
                b'0'..=b'9' => (self.text[self.pos + i] - b'0') as u32,
                b'a'..=b'f' => (self.text[self.pos + i] - b'a' + 10) as u32,
                b'A'..=b'F' => (self.text[self.pos + i] - b'A' + 10) as u32,
                _ => return Err("Invalid JSON unicode escape".to_string()),
            };
            value = (value << 4) | digit;
        }
        self.pos += 4;
        Ok(value)
    }

    fn parse_string(&mut self) -> ConvResult<String> {
        self.expect(b'"')?;
        let mut out = String::new();
        let mut run_start = self.pos;
        loop {
            let Some(byte) = self.peek() else {
                return Err("Unterminated JSON string".to_string());
            };
            if byte == b'"' {
                let slice = &self.text[run_start..self.pos];
                out.push_str(
                    std::str::from_utf8(slice).map_err(|_| "Invalid UTF-8 in JSON string")?,
                );
                self.pos += 1;
                return Ok(out);
            }
            if byte < 0x20 {
                return Err("Unescaped control character in JSON string".to_string());
            }
            if byte != b'\\' {
                self.pos += 1;
                continue;
            }
            let slice = &self.text[run_start..self.pos];
            out.push_str(std::str::from_utf8(slice).map_err(|_| "Invalid UTF-8 in JSON string")?);
            self.pos += 1;
            let escaped = self
                .peek()
                .ok_or_else(|| "Unterminated JSON escape".to_string())?;
            self.pos += 1;
            match escaped {
                b'"' => out.push('"'),
                b'\\' => out.push('\\'),
                b'/' => out.push('/'),
                b'b' => out.push('\u{0008}'),
                b'f' => out.push('\u{000c}'),
                b'n' => out.push('\n'),
                b'r' => out.push('\r'),
                b't' => out.push('\t'),
                b'u' => {
                    let first = self.hex4()?;
                    let codepoint = if (0xd800..=0xdbff).contains(&first) {
                        require(
                            self.pos + 2 <= self.text.len()
                                && self.text[self.pos] == b'\\'
                                && self.text[self.pos + 1] == b'u',
                            "Missing low surrogate in JSON string",
                        )?;
                        self.pos += 2;
                        let second = self.hex4()?;
                        require(
                            (0xdc00..=0xdfff).contains(&second),
                            "Invalid low surrogate in JSON string",
                        )?;
                        0x10000 + ((first - 0xd800) << 10) + (second - 0xdc00)
                    } else {
                        require(
                            !(0xdc00..=0xdfff).contains(&first),
                            "Unexpected low surrogate in JSON string",
                        )?;
                        first
                    };
                    out.push(
                        char::from_u32(codepoint)
                            .ok_or_else(|| "Invalid JSON codepoint".to_string())?,
                    );
                }
                _ => return Err("Invalid JSON string escape".to_string()),
            }
            run_start = self.pos;
        }
    }

    fn parse_number(&mut self) -> ConvResult<JsonValue> {
        let start = self.pos;
        if self.peek() == Some(b'-') {
            self.pos += 1;
        }
        match self.peek() {
            Some(b'0') => {
                self.pos += 1;
            }
            Some(b'1'..=b'9') => {
                self.pos += 1;
                while matches!(self.peek(), Some(b'0'..=b'9')) {
                    self.pos += 1;
                }
            }
            _ => return Err("Invalid JSON number".to_string()),
        }
        if self.peek() == Some(b'.') {
            self.pos += 1;
            let frac_start = self.pos;
            while matches!(self.peek(), Some(b'0'..=b'9')) {
                self.pos += 1;
            }
            require(self.pos > frac_start, "Invalid JSON fraction")?;
        }
        if matches!(self.peek(), Some(b'e') | Some(b'E')) {
            self.pos += 1;
            if matches!(self.peek(), Some(b'+') | Some(b'-')) {
                self.pos += 1;
            }
            let exp_start = self.pos;
            while matches!(self.peek(), Some(b'0'..=b'9')) {
                self.pos += 1;
            }
            require(self.pos > exp_start, "Invalid JSON exponent")?;
        }
        let slice = std::str::from_utf8(&self.text[start..self.pos]).unwrap();
        let value = slice
            .parse::<f64>()
            .map_err(|_| "Invalid JSON number".to_string())?;
        require(value.is_finite(), "JSON number out of range")?;
        Ok(JsonValue::Number(value))
    }
}

pub fn push_json_string(out: &mut String, value: &str) {
    out.push('"');
    for ch in value.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            '\u{0008}' => out.push_str("\\b"),
            '\u{000c}' => out.push_str("\\f"),
            c if (c as u32) < 0x20 => {
                out.push_str(&format!("\\u{:04x}", c as u32));
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

pub fn push_json_string_array(out: &mut String, items: &[String]) {
    out.push('[');
    for (index, item) in items.iter().enumerate() {
        if index > 0 {
            out.push(',');
        }
        push_json_string(out, item);
    }
    out.push(']');
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_nested_values_escapes_and_surrogates() {
        let value = parse_json(
            br#"{"a": [1, -2, 3.5, true, false, null, "\u0041\uD83D\uDE00\n\"\\"], "b": {"x": "y"}}"#,
        )
        .unwrap();
        let arr = value.get("a").unwrap().as_array().unwrap();
        assert_eq!(arr[0].as_i32(), Some(1));
        assert_eq!(arr[1].as_i32(), Some(-2));
        assert_eq!(arr[2].as_f64(), Some(3.5));
        assert_eq!(arr[6].as_str(), Some("A\u{1f600}\n\"\\"));
        assert_eq!(
            value.get("b").unwrap().get("x").unwrap().as_str(),
            Some("y")
        );
        let mut encoded = String::new();
        push_json_string(&mut encoded, arr[6].as_str().unwrap());
        assert_eq!(parse_json(encoded.as_bytes()).unwrap(), arr[6]);
    }

    #[test]
    fn rejects_malformed_and_deeply_nested_json() {
        for bad in [
            &b""[..],
            b"{\"a\":1,}",
            b"[1,]",
            b"01",
            b"1e",
            b"\"unterminated",
            b"\"bad \\x\"",
            b"\"\\uD800\"",
            b"\"\\uDC00\"",
            b"true false",
            b"NaN",
        ] {
            assert!(parse_json(bad).is_err(), "should reject: {:?}", bad);
        }
        let deep = format!("{}0{}", "[".repeat(80), "]".repeat(80));
        assert!(parse_json(deep.as_bytes()).is_err());
    }
}
