use adblock::lists::FilterSet;
use adblock::request::{Request, RequestError};
use adblock::resources::{InMemoryResourceStorage, Resource, ResourceImpl, ResourceStorageBackend};
use adblock::Engine;
use std::sync::LazyLock;

#[cfg(target_os = "android")]
mod android;

/// Build a complete candidate before the browser replaces its active engine.
pub fn compile(lists: impl IntoIterator<Item = String>) -> Engine {
    let mut filters = FilterSet::new(false);
    for list in lists {
        filters.add_filter_list(list, Default::default());
    }
    from_filters(filters)
}

struct BundledScriptlets;

impl ResourceStorageBackend for BundledScriptlets {
    fn get_resource(&self, name: &str) -> Option<ResourceImpl> {
        static CATALOG: LazyLock<InMemoryResourceStorage> = LazyLock::new(|| {
            let resources: Vec<Resource> =
                serde_json::from_slice(include_bytes!("../resources/brave/scriptlets.json"))
                    .expect("invalid bundled Brave scriptlet catalog");
            InMemoryResourceStorage::from_resources(resources)
        });
        CATALOG.get_resource(name)
    }
}

fn from_filters(filters: FilterSet) -> Engine {
    let mut engine = Engine::new_with_filter_set(filters);
    engine.use_resource_storage(BundledScriptlets);
    engine
}

pub fn decision(
    engine: &Engine,
    url: &str,
    source: &str,
    kind: &str,
    method: &str,
) -> Result<serde_json::Value, RequestError> {
    use serde_json::json;
    let request = Request::new(url, source, kind, method)?;
    let result = engine.check_network_request(&request);
    let mut out = if result.should_block() {
        json!({"action":"block","reason":"network-rule"})
    } else if let Some(url) = result.rewritten_url {
        json!({"action":"rewrite","rewriteURL":url,"reason":"removeparam"})
    } else {
        json!({"action":"allow","reason":if result.exception.is_some() {"exception"} else {"no-match"}})
    };
    if matches!(
        kind,
        "document" | "subdocument" | "main_frame" | "sub_frame"
    ) {
        if let Some(csp) = engine.get_csp_directives(&request) {
            out["responseModifiers"] = json!({"csp":[csp]});
        }
    }
    if let Some(filter) = result.exception.or(result.filter) {
        if let Some(rule) = filter.raw_line {
            out["rule"] = rule.into();
        }
        if let Some(location) = filter.source_location {
            out["sourceIndex"] = location.source_index.into();
            out["sourceLine"] = (location.line_number + 1).into();
        }
    }
    Ok(out)
}
pub fn cosmetic_plan(
    engine: &Engine,
    url: &str,
    classes: &[String],
    ids: &[String],
) -> serde_json::Value {
    let resources = engine.url_cosmetic_resources(url);
    let mut selectors = resources.hide_selectors;
    if !resources.generichide {
        selectors.extend(engine.hidden_class_id_selectors(classes, ids, &resources.exceptions));
    }
    let mut selectors: Vec<_> = selectors.into_iter().collect();
    selectors.sort_unstable();
    // Keep each selector in its own rule. One unsupported selector must not
    // invalidate all the other selectors in Chrome's CSS parser.
    let mut sheet = String::new();
    for selector in selectors {
        sheet.push_str(&selector);
        sheet.push_str("{display:none!important}\n");
    }
    serde_json::json!({"css": [sheet]})
}
