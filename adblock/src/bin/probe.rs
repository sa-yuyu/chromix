use chromix_adblock::RuleLists;
use std::{
    env,
    error::Error,
    fs,
    io::{self, BufRead},
    time::Instant,
};

fn memory(stage: &str) -> io::Result<()> {
    let rollup = fs::read_to_string("/proc/self/smaps_rollup")?;
    let pss = rollup
        .lines()
        .find(|line| line.starts_with("Pss:"))
        .ok_or_else(|| io::Error::other("missing PSS"))?;
    eprintln!("{stage} {pss}");
    Ok(())
}

fn main() -> Result<(), Box<dyn Error>> {
    let paths: Vec<_> = env::args_os().skip(1).collect();
    if paths.is_empty() {
        return Err(
            "usage: chromix-adblock-probe LIST... (stdin: URL SOURCE_URL TYPE per line)".into(),
        );
    }
    memory("baseline")?;
    let start = Instant::now();
    let mut filters = RuleLists::default();
    for path in paths {
        let list = fs::read_to_string(path)?;
        filters.add_list(list, Default::default());
    }
    let engine = filters.compile();
    eprintln!("ready_ms={}", start.elapsed().as_millis());
    memory("ready")?;
    for line in io::stdin().lock().lines() {
        let line = line?;
        let fields: Vec<_> = line.split_whitespace().collect();
        let [url, source, kind] = fields.as_slice() else {
            return Err("expected URL SOURCE_URL TYPE".into());
        };
        let result = engine
            .check_network_request(url, source, kind, "GET")
            .map_err(|e| format!("invalid request: {e:?}"))?;
        println!(
            "blocked={} exception={}",
            result.should_block(),
            result.exception.is_some()
        );
    }
    Ok(())
}
