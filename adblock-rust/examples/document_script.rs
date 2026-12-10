//! Print the main-world program for a document given a filter list on stdin.
use std::io::{self, Read};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let url = std::env::args().nth(1).ok_or("expected document URL")?;
    let mut list = String::new();
    io::stdin().read_to_string(&mut list)?;
    let program = chromix_filter::compile([list])
        .url_cosmetic_resources(&url)
        .injected_script;
    print!("{program}");
    Ok(())
}
