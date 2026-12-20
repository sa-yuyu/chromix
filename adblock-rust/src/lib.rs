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
    for mut list in lists {
        normalize_csp(&mut list, Default::default());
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

// The parser requires lowercase option names. Only change actual CSP option tokens,
// preserving policy values, source positions and non-network rules.
fn normalize_csp(text: &mut str, options: adblock::lists::ParseOptions) -> bool {
    use adblock::lists::{parse_filter, ParsedLine};
    let mut found = false;
    let mut rest = text;
    while !rest.is_empty() {
        let end = rest.find('\n').map_or(rest.len(), |i| i + 1);
        let (line, tail) = rest.split_at_mut(end);
        rest = tail;
        let Some((_, opts)) = line.rsplit_once('$') else {
            continue;
        };
        if line.trim_start().starts_with('!') {
            continue;
        }
        let mut offset = line.len() - opts.len();
        for option in opts.split(',') {
            if !option
                .get(..4)
                .is_some_and(|s| s.eq_ignore_ascii_case("csp="))
            {
                offset += option.len() + 1;
                continue;
            }
            let mut candidate = line.to_owned();
            candidate[offset..offset + 3].make_ascii_lowercase();
            if let Ok(ParsedLine::Network(rule)) = parse_filter(&candidate, false, options) {
                if rule.is_csp() {
                    found |= !candidate.trim_start().starts_with("@@")
                        && !rule.is_badfilter()
                        && rule.modifier_option.is_some();
                    line[offset..offset + 3].make_ascii_lowercase();
                }
            }
            break;
        }
    }
    found
}

#[test]
fn csp_options_are_validated_without_changing_policy_values() {
    let mut ignored = String::from("! comment $CSP=test\n||a.test/?csp=1\n||a.test^$CSP=test,image\n@@||a.test^$CSP=script-src 'none'\n||a.test^$csp=x,badfilter");
    assert!(!normalize_csp(&mut ignored, Default::default()));
    let mut active = String::from(
        "||a.test^$domain=a.test,CsP=script-src 'nonce-AbC'\n||b.test^$CSP=default-src 'none'",
    );
    assert!(normalize_csp(&mut active, Default::default()));
    assert!(active.contains(",csp=script-src 'nonce-AbC'"));
    assert!(active.contains("$csp=default-src 'none'"));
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
        if selector.is_empty() {
            continue;
        }
        sheet.push_str(&selector);
        sheet.push_str("{display:none!important}\n");
    }
    let css = if sheet.is_empty() {
        Vec::new()
    } else {
        vec![sheet]
    };
    serde_json::json!({"css": css})
}
