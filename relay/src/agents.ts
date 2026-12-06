/**
 * Connected agents: one entry per OAuth client that holds a grant.
 *
 * The grants live in the OAuth library's KV. The last time an agent called
 * `/mcp` lives in the PhoneSession object, keyed by client id, because the
 * library does not track use.
 */

/** Set by the Worker on the way to the PhoneSession. Any value a caller sends is replaced. */
export const AGENT_HEADER = "x-pocket-agent";
export const MAX_AGENT_ID_LENGTH = 200;
/** One owner. The grant `userId`; it must not contain a colon. */
export const OWNER = "owner";

export interface GrantFacts {
  id: string;
  clientId: string;
  /** Unix seconds, as the OAuth library stores it. */
  createdAt: number;
}

export interface AgentSummary {
  clientId: string;
  name: string;
  /** Unix milliseconds of the newest grant. */
  connectedAt: number;
  /** Unix milliseconds of the last `/mcp` call, or null if it never called. */
  lastUsedAt: number | null;
  grants: number;
}

export function summarizeAgents(
  grants: readonly GrantFacts[],
  usage: ReadonlyMap<string, number>,
  names: ReadonlyMap<string, string>,
): AgentSummary[] {
  const byClient = new Map<string, AgentSummary>();
  for (const grant of grants) {
    const connectedAt = grant.createdAt * 1000;
    const existing = byClient.get(grant.clientId);
    if (existing == null) {
      byClient.set(grant.clientId, {
        clientId: grant.clientId,
        name: names.get(grant.clientId) || grant.clientId,
        connectedAt,
        lastUsedAt: usage.get(grant.clientId) ?? null,
        grants: 1,
      });
    } else {
      existing.grants += 1;
      existing.connectedAt = Math.max(existing.connectedAt, connectedAt);
    }
  }
  return [...byClient.values()].sort(
    (a, b) => (b.lastUsedAt ?? b.connectedAt) - (a.lastUsedAt ?? a.connectedAt),
  );
}
