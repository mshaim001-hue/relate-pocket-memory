/**
 * Bindings that `wrangler types` cannot know about.
 * `OAUTH_PROVIDER` is added to `env` by @cloudflare/workers-oauth-provider for
 * the handlers it calls. `AUTH_REQUEST_TTL_SECONDS` is only set by the tests.
 * `READ_LINK_TOKEN` is an optional Wrangler secret.
 */
interface Env {
  OAUTH_PROVIDER: import("@cloudflare/workers-oauth-provider").OAuthHelpers;
  AUTH_REQUEST_TTL_SECONDS?: string;
  /** Secret part of the read link `/r/<secret>/mcp`. Unset means no read link. */
  READ_LINK_TOKEN?: string;
}
