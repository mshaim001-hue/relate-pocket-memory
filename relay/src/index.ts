import { PhoneSession } from "./durable";
import { MCP_PATH, providerFor } from "./oauth";
export { PhoneSession };
const BARE_METADATA_PATH = "/.well-known/oauth-protected-resource";
export default {
  /**
   * Every request goes through the OAuth provider. It answers discovery,
   * `/register` and `/token`, guards `/mcp`, and hands the rest (status page,
   * `/authorize`, `/phone`, `/snapshot`, `/agents`) to the handler in oauth.ts.
   */
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const url = new URL(request.url);
    // Some clients ask for the bare well-known path before the path-aware one.
    // The library only serves the path-aware address, so answer both with the same document.
    if (url.pathname === BARE_METADATA_PATH) {
      url.pathname = `${BARE_METADATA_PATH}${MCP_PATH}`;
      return providerFor(url.origin).fetch(new Request(url, request), env, ctx);
    }
    return providerFor(url.origin).fetch(request, env, ctx);
  },
};
