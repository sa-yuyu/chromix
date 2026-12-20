use adblock::request::Request;
use chromix_filter::compile;

#[test]
fn chinese_list_samples_and_modifier_boundaries() {
    let engine = compile([
        include_str!("fixtures/chinese-rules.txt").into(),
        "##.ad-banner\n@@||plain.test^$generichide\nexample.test##.promo\nquiet.example.test#@#.promo\n||policy.test^$csp=script-src 'none'\n||query.test^$removeparam=track\n||unsupported.test^$denyallow=cdn.test".into(),
    ]);
    let check = |url, kind| {
        chromix_filter::decision(&engine, url, "https://news.test/", kind, "GET").unwrap()
    };
    assert_eq!(
        check("https://www.iyxdm.com/js/gad_a.js", "script")["action"],
        "block"
    );
    assert_eq!(
        check("https://unsupported.test/a", "image")["action"],
        "allow"
    );
    assert_eq!(
        check("https://query.test/?track=1&keep=2", "document")["rewriteURL"],
        "https://query.test/?keep=2"
    );
    assert_eq!(
        check("https://policy.test/", "document")["responseModifiers"]["csp"][0],
        "script-src 'none'"
    );
    assert!(check("https://policy.test/image", "image")
        .get("responseModifiers")
        .is_none());
    let css = |url| {
        chromix_filter::cosmetic_plan(&engine, url, &["ad-banner".into()], &[])["css"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|v| v.as_str())
            .collect::<Vec<_>>()
            .join("\n")
    };
    assert!(css("https://w.waipian.sbs/").contains(".popup-tips"));
    assert!(css("https://example.test/").contains(".ad-banner"));
    assert!(!css("https://plain.test/").contains(".ad-banner"));
    assert_eq!(
        chromix_filter::cosmetic_plan(&engine, "https://plain.test/", &["ad-banner".into()], &[])["css"],
        serde_json::json!([])
    );
    assert!(css("https://example.test/").contains(".promo"));
    assert!(!css("https://quiet.example.test/").contains(".promo"));
}

#[test]
fn resource_follows_document_scope_and_exceptions() {
    let engine = compile(["example.org##+js(set-constant, showAds, false)\nquiet.example.org#@#+js(set-constant, showAds, false)\nmissing.test##+js(unknown-resource, flag, true)".into()]);
    for (host, expected) in [
        ("example.org", true),
        ("child.example.org", true),
        ("quiet.example.org", false),
        ("missing.test", false),
        ("unrelated.test", false),
    ] {
        let page = engine.url_cosmetic_resources(&format!("https://{host}/"));
        assert_eq!(!page.injected_script.is_empty(), expected, "{host}");
    }
}

#[test]
fn main_world_resources_include_dependencies_and_gate_trusted_aliases() {
    let engine = compile(["news.test##+js(json-prune, promotion)\nad.test##+js(aopr, flag)\nconsent.test##+js(didomi-reject)\nprivate.test##+js(trusted-set, flag, true)".into()]);
    for (host, marker) in [
        ("news", "function safeSelf("),
        ("ad", "function abortOnPropertyRead("),
        ("consent", "consentRRDidomi"),
    ] {
        let program = engine
            .url_cosmetic_resources(&format!("https://{host}.test"))
            .injected_script;
        assert!(program.contains(marker), "{host}");
    }
    assert!(engine
        .url_cosmetic_resources("https://private.test")
        .injected_script
        .is_empty());
}

#[test]
fn network_matching_preserves_restrictions_and_exceptions() {
    let engine = compile([
        "||assets.test^$script,3p\n@@||assets.test/allowed.js$script\n||popup.test^$popup".into(),
    ]);
    for (url, kind, blocked) in [
        ("https://assets.test/banner.js", "script", true),
        ("https://assets.test/allowed.js", "script", false),
        ("https://assets.test/banner.png", "image", false),
        ("https://popup.test/", "document", false),
    ] {
        let req = Request::new(url, "https://example.org/", kind, "GET").unwrap();
        assert_eq!(engine.check_network_request(&req).should_block(), blocked);
    }
}
