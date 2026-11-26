package org.solarframework.proxyserver.obj.ratelimit;

import org.solarframework.json.JSONItem;

import java.util.ArrayList;
import java.util.List;

/** Manual proxy request limits, stored separately from domains because they control traffic rather than routing. */
public class ProxyRateLimitsJSON implements JSONItem<ProxyRateLimitsJSON> {
    private final List<RateLimitRule> rules;

    @Override
    public String file() { return "config/proxy/rate-limits.json"; }

    public ProxyRateLimitsJSON(List<RateLimitRule> rules) {
        this.rules = rules;
    }

    public List<RateLimitRule> rules() { return rules; }

    public static List<RateLimitRule> read() { return JSONItem.ReadOrCreate(ProxyRateLimitsJSON.class, new ProxyRateLimitsJSON(new ArrayList<>())).rules(); }
}
