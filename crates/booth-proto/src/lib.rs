// Generated code inherits doc comments from the .proto files, whose
// formatting trips clippy's markdown heuristics.
#![allow(clippy::doc_lazy_continuation)]

//! Prost-generated types for the Volcano AST protocol.
//!
//! Sources of truth are the `.proto` files in `protos/` (shared with the
//! legacy Python implementation). Packages all share the `data.speech.`
//! prefix and are mounted as flat sibling modules so that prost's relative
//! `super::` cross-package paths resolve.

/// `data.speech.event` — event type enum (session/TTS/subtitle event codes).
pub mod event {
    include!(concat!(env!("OUT_DIR"), "/data.speech.event.rs"));
}

/// `data.speech.common` — RequestMeta / ResponseMeta.
pub mod common {
    include!(concat!(env!("OUT_DIR"), "/data.speech.common.rs"));
}

/// `data.speech.understanding` — Audio, User, Corpus, status codes.
pub mod understanding {
    include!(concat!(env!("OUT_DIR"), "/data.speech.understanding.rs"));
}

/// `data.speech.ast` — TranslateRequest / TranslateResponse / ReqParams.
pub mod ast {
    include!(concat!(env!("OUT_DIR"), "/data.speech.ast.rs"));
}
