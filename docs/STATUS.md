# The website's player count

The BSP website shows "● N online" on its homepage. It reads it once a minute from this plugin: `GET https://status.buildsecureprotect.com/status` answers `{"online":12,"max":200}`. That is the players on the network (silent staff left out) and the proxy's `show-max-players`; nothing else is shown. Website request 21, decision D47. The contract is in `docs/API.md`, "HTTP: the public player count".

## How it is reached

```
browser on buildsecureprotect.com ──HTTPS──> Cloudflare (status.buildsecureprotect.com, path ^/status$ only)
   ──tunnel──> cloudflared on mc-main ──> 172.18.0.1:8765 (the Pterodactyl allocation) ──> the proxy's container 0.0.0.0:8765
   ──> this plugin's web server: GET /status
```

It is the same port and the same small web server as the Fourthwall webhook (`docs/STORE.md`), which keeps its own path and answers.

## Switching it on

1. In `plugins/bsp_velocity_additions/config.toml`, under `[status]`, set `enabled = true` and restart the proxy. The log shows `Public player count: on, GET /status on 0.0.0.0:8765 for https://buildsecureprotect.com, https://www.buildsecureprotect.com`. It works with the store on or off. The address and port come from `[http]` in `store.toml`, written on the first start.
2. **Cloudflare, one-time:** in Zero Trust → Networks → Tunnels → the mc-main tunnel → Public Hostname (or "Published application routes") → Add:
   - Subdomain `status`, Domain `buildsecureprotect.com`;
   - Path `^/status$`, so only the count is reachable on this hostname;
   - Service URL `http://172.18.0.1:8765`. That is the address Wings publishes the `127.0.0.1:8765` allocation on, the same as the store's route.

   Save, and Cloudflare adds the DNS record itself.
3. **Check** by opening `https://status.buildsecureprotect.com/status` in a browser. You should see `{"online":…,"max":…}`.

Nothing on Cloudflare needs a firewall change: browsers fetch it like any page, and Bot Fight Mode is off for this zone.
