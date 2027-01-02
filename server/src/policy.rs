use serde::Deserialize;
use std::{fmt, path::Path};

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum UaTier {
    #[default]
    Allow,
    Block,
}

/// Lowercase User-Agent fragments of clients that are refused.
#[derive(Clone, Debug, Default)]
pub struct UaPolicy {
    pub block: Vec<String>,
}

#[derive(Deserialize)]
#[serde(default, deny_unknown_fields)]
#[derive(Default)]
struct PolicyFile {
    // Older policy files list allowed clients, which are the default now.
    #[serde(rename = "allow")]
    _allow: Vec<String>,
    block: Vec<String>,
}

#[derive(Debug)]
pub enum PolicyError {
    Io(std::io::Error),
    Json(serde_json::Error),
}
impl fmt::Display for PolicyError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(e) => write!(f, "read User-Agent policy: {e}"),
            Self::Json(e) => write!(f, "parse User-Agent policy: {e}"),
        }
    }
}
impl std::error::Error for PolicyError {}

impl UaPolicy {
    pub fn from_json(data: &[u8]) -> Result<Self, PolicyError> {
        let file: PolicyFile = serde_json::from_slice(data).map_err(PolicyError::Json)?;
        Ok(Self {
            block: file
                .block
                .iter()
                .map(|pattern| pattern.trim().to_lowercase())
                // An empty fragment would match every client.
                .filter(|pattern| !pattern.is_empty())
                .collect(),
        })
    }
    /// An empty path means no policy.
    pub fn load(path: &Path) -> Result<Self, PolicyError> {
        if path.as_os_str().is_empty() {
            return Ok(Self::default());
        }
        Self::from_json(&std::fs::read(path).map_err(PolicyError::Io)?)
    }
    pub fn resolve(&self, user_agent: &str) -> UaTier {
        let ua = user_agent.to_lowercase();
        if self.block.iter().any(|pattern| ua.contains(pattern)) {
            UaTier::Block
        } else {
            UaTier::Allow
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn policy_files_are_strict_and_normalized() {
        for input in [
            "",
            "{",
            "null",
            "{} {}",
            r#"{"unknown":[]}"#,
            r#"{"block":"x"}"#,
            // The original server had these two rules. A file that still names them is refused.
            r#"{"advert":["x"]}"#,
            r#"{"rickroll":["x"]}"#,
        ] {
            assert!(UaPolicy::from_json(input.as_bytes()).is_err(), "{input}");
        }
        let policy =
            UaPolicy::from_json(br#"{"allow":["second"],"block":[" SECOND ",""]}"#).unwrap();
        assert_eq!(policy.block, ["second"]);
        UaPolicy::from_json(include_bytes!("../ua_policy.example.json")).unwrap();
        assert_eq!(
            UaPolicy::load(Path::new("")).unwrap().resolve("anything"),
            UaTier::Allow
        );
    }

    #[test]
    fn only_named_clients_are_refused() {
        let policy = UaPolicy::from_json(br#"{"block":["B"]}"#).unwrap();
        for (ua, tier) in [
            ("bar", UaTier::Block),
            ("RA", UaTier::Allow),
            ("", UaTier::Allow),
        ] {
            assert_eq!(policy.resolve(ua), tier);
        }
    }
}
