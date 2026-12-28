export type Session = { accessToken: string; email: string; role: string };
export type Account = { id: string; name: string; balance: number };
export type Payee = { id: string; name: string; destination: string };
export type Payment = {
  id: string;
  kind: string;
  originalKind?: string;
  amount: number;
  accountId: string;
  targetId: string;
  status: string;
  createdAt: string;
  reference: string;
};
export type Schedule = Payment & { frequency: string; nextRun: string };
export type Notice = { id: string; message: string; createdAt: string };
export type Ops = {
  users: number;
  accounts: number;
  payments: number;
  discrepancies: number;
  alerts: Payment[];
  audit: { action: string; createdAt: string }[];
};
export type Analysis = {
  summary: string;
  indicators: string[];
  recommendation: string;
  source: string;
};

let session: Session | null;
let refreshing: Promise<Session> | undefined;

export async function authenticate(
  action: string,
  data?: unknown,
): Promise<Session> {
  const response = await fetch("/api/auth/" + action, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(data),
  });
  if (!response.ok)
    throw new Error(
      (await response.json().catch(() => null))?.message ||
        "Please sign in again.",
    );
  session = response.status === 204 ? null : await response.json();
  return session!;
}

export async function api<T>(
  path: string,
  data?: unknown,
  key?: string,
  method = data ? "POST" : "GET",
): Promise<T> {
  const send = () =>
    fetch("/api/" + path, {
      method,
      headers: {
        Authorization: "Bearer " + session?.accessToken,
        ...(data !== undefined && { "Content-Type": "application/json" }),
        ...(key && { "Idempotency-Key": key }),
      },
      body: JSON.stringify(data),
    });
  let response = await send();
  if (response.status === 401 && session) {
    refreshing ??= authenticate("refresh").finally(
      () => (refreshing = undefined),
    );
    try {
      await refreshing;
    } catch (error) {
      window.dispatchEvent(new Event("expired"));
      throw error;
    }
    response = await send();
  }
  if (!response.ok)
    throw new Error(
      (await response.json().catch(() => null))?.message ||
        "Request failed. Check your connection and try again.",
    );
  if (response.status === 204) return undefined as T;
  return path === "statement"
    ? ((await response.blob()) as T)
    : response.json();
}
