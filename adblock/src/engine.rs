use adblock::{
    blocker::BlockerResult,
    lists::{FilterSet, ParseOptions},
    request::{Request, RequestError},
    Engine,
};

pub struct RuleLists(FilterSet);

impl Default for RuleLists {
    fn default() -> Self {
        Self(FilterSet::new(false))
    }
}

impl RuleLists {
    pub fn add_list(&mut self, text: String, options: ParseOptions) {
        self.0.add_filter_list(text, options);
    }

    pub fn compile(self) -> NetworkEngine {
        NetworkEngine(Engine::new_with_filter_set(self.0))
    }
}

pub struct NetworkEngine(Engine);

impl NetworkEngine {
    pub fn check_network_request(
        &self,
        url: &str,
        source_url: &str,
        resource_type: &str,
        method: &str,
    ) -> Result<BlockerResult, RequestError> {
        let request = Request::new(url, source_url, resource_type, method)?;
        Ok(self.0.check_network_request(&request))
    }
}
