use chromix_adblock::RuleLists;

#[test]
fn combines_lists_and_applies_request_context() {
    let mut rules = RuleLists::default();
    rules.add_list(
        "||ads.example^$script,third-party,method=POST".into(),
        Default::default(),
    );
    rules.add_list("@@||ads.example/keep.js$script".into(), Default::default());
    let engine = rules.compile();
    for (url, source, kind, method, blocked, excepted) in [
        (
            "https://ads.example/ad.js",
            "https://site.test",
            "script",
            "POST",
            true,
            false,
        ),
        (
            "https://ads.example/keep.js",
            "https://site.test",
            "script",
            "POST",
            false,
            true,
        ),
        (
            "https://ads.example/ad.js",
            "https://site.test",
            "script",
            "GET",
            false,
            false,
        ),
        (
            "https://ads.example/ad.js",
            "https://site.test",
            "image",
            "POST",
            false,
            false,
        ),
        (
            "https://ads.example/ad.js",
            "https://ads.example",
            "script",
            "POST",
            false,
            false,
        ),
    ] {
        let result = engine
            .check_network_request(url, source, kind, method)
            .unwrap();
        assert_eq!(
            (result.should_block(), result.exception.is_some()),
            (blocked, excepted),
            "{method} {kind} {url} from {source}"
        );
    }
    assert!(engine
        .check_network_request("", "https://site.test", "script", "GET")
        .is_err());
}
