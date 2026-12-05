import { authorized, secretForPath } from "./auth";
import { PhoneSession } from "./durable";

export { PhoneSession };

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    const secretName = secretForPath(url.pathname);
    if (secretName == null || !methodAllowed(request.method, url.pathname)) {
      return new Response("not found", { status: 404 });
    }
    const expected = secretName === "PHONE_TOKEN" ? env.PHONE_TOKEN : env.CLIENT_TOKEN;
    if (!(await authorized(request, expected))) {
      return new Response("unauthorized", { status: 401 });
    }
    const stub = env.PHONE_SESSION.get(env.PHONE_SESSION.idFromName("owner"));
    return stub.fetch(request);
  },
};

function methodAllowed(method: string, pathname: string): boolean {
  if (pathname === "/mcp") return method === "POST";
  if (pathname === "/phone") return method === "GET";
  if (pathname === "/snapshot") return method === "PUT" || method === "GET";
  return false;
}
