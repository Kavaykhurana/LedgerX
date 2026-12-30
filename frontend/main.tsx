import { useEffect, useRef, useState, type FormEvent } from "react";
import { createRoot } from "react-dom/client";
import {
  ArrowDownLeft,
  ArrowUpRight,
  ArrowRightLeft,
  Bell,
  BookOpen,
  CalendarClock,
  Download,
  LogOut,
  Plus,
  RefreshCw,
  X,
} from "lucide-react";
import {
  api,
  authenticate,
  type Session,
  type Account,
  type Payee,
  type Payment,
  type Schedule,
  type Notice,
  type Ops,
  type Analysis,
} from "./api";
import "@fontsource-variable/inter/index.css";
import "./style.css";

const illustration = (
  <img alt="" src={new URL("./illustration.svg", import.meta.url).href} />
);
const brand = (
  <strong className="brand">
    <BookOpen aria-hidden />
    LedgerX
  </strong>
);
const money = (n: number) =>
  n.toLocaleString("en-IN", { style: "currency", currency: "INR" });
const date = (s: string) =>
  new Date(s).toLocaleString("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
  });
const fields = (e: FormEvent<HTMLFormElement>) =>
  Object.fromEntries(new FormData(e.currentTarget)) as Record<string, string>;
const label = (s: string) => s.charAt(0) + s.slice(1).toLowerCase();

function App() {
  const [user, setUser] = useState<Session | null>();
  const [signup, setSignup] = useState(false);
  const [oauth, setOauth] = useState(false);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    authenticate("refresh")
      .then(setUser)
      .catch(() => setUser(null));
    fetch("/api/auth/options")
      .then((r) => r.json())
      .then((r) => setOauth(r.oauth))
      .catch(() => {});
    const expired = () => {
      setUser(null);
      setSignup(false);
      setError("Session expired. Sign in again.");
    };
    window.addEventListener("expired", expired);
    return () => window.removeEventListener("expired", expired);
  }, []);
  async function sign(action: string, data?: Record<string, string>) {
    setBusy(true);
    setError("");
    try {
      setUser(await authenticate(action, data));
      setSignup(false);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  if (user === undefined) return <main role="status">Opening LedgerX…</main>;
  if (user)
    return (
      <Workspace user={user} logout={() => sign("logout")} signError={error} />
    );
  return (
    <main className="auth">
      <section>
        {brand}
        <h1>
          Banking, <br />
          on <mark>paper.</mark>
        </h1>
        <p>
          Move simulated rupees between accounts and follow every entry in your
          ledger.
        </p>
        {illustration}
      </section>
      <form
        className="panel"
        onSubmit={(e) => {
          e.preventDefault();
          sign(signup ? "register" : "login", fields(e));
        }}
      >
        <h2>{signup ? "Create your profile" : "Sign in"}</h2>
        <label>
          Email
          <input
            type="email"
            name="email"
            required
            autoComplete="email"
            maxLength={254}
          />
        </label>
        <label>
          Password
          <input
            type="password"
            name="password"
            required
            minLength={8}
            maxLength={72}
            autoComplete={signup ? "new-password" : "current-password"}
          />
          {signup && <small>Use at least 8 characters.</small>}
        </label>
        {error && <p role="alert">{error}</p>}
        <button className="primary" disabled={busy}>
          {busy ? "Please wait…" : signup ? "Register" : "Sign in"}
        </button>
        {oauth && (
          <a href="/oauth2/authorization/google">Continue with Google</a>
        )}
        <button
          type="button"
          disabled={busy}
          onClick={() => {
            setSignup(!signup);
            setError("");
          }}
        >
          {signup ? "Back to sign in" : "Create a profile"}
        </button>
        {!signup && (
          <button className="demo" type="button" disabled={busy} onClick={() => sign("demo", {})}>
            Explore demo accounts →
          </button>
        )}
        <small>Simulation only. Never enter banking credentials.</small>
      </form>
    </main>
  );
}

const kinds = ["Deposit", "Withdrawal", "Transfer", "External"];
function Workspace({
  user,
  logout,
  signError,
}: {
  user: Session;
  logout: () => void;
  signError: string;
}) {
  const customer = user.role === "CUSTOMER";
  const pages = customer
    ? ["Overview", "Activity", "Beneficiaries", "Schedules"]
    : ["Monitoring", "Audit log", "Analysis"];
  const [page, go] = useState(pages[0]);
  const [accounts, setAccounts] = useState<Account[]>([]);
  const [payments, setPayments] = useState<Payment[]>([]);
  const [payees, setPayees] = useState<Payee[]>([]);
  const [schedules, setSchedules] = useState<Schedule[]>([]);
  const [notices, setNotices] = useState<Notice[]>([]);
  const [ops, setOps] = useState<Ops>();
  const [analysis, setAnalysis] = useState<Analysis>();
  const [error, setError] = useState("");
  const [pollError, setPollError] = useState(false);
  const [success, setSuccess] = useState("");
  const [loadFailed, setLoadFailed] = useState(false);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [action, open] = useState("");
  const [selected, select] = useState<Payment>();
  const [filter, setFilter] = useState("");
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState("");
  const [status, setStatus] = useState("");
  function resetFilters(account = "") {
    setFilter(account);
    setQuery("");
    setKind("");
    setStatus("");
  }
  const dialog = useRef<HTMLDialogElement>(null);
  const retry = useRef({ body: "", key: "" });
  async function load() {
    setLoading(true);
    setError("");
    try {
      if (customer) {
        const [a, p, b, s] = await Promise.all([
          api<Account[]>("accounts"),
          api<Payment[]>("payments"),
          api<Payee[]>("beneficiaries"),
          api<Schedule[]>("schedules"),
        ]);
        setAccounts(a);
        setPayments(p);
        setPayees(b);
        setSchedules(s);
      } else setOps(await api<Ops>("ops"));
      setLoadFailed(false);
    } catch {
      setLoadFailed(true);
    } finally {
      setLoading(false);
    }
  }
  useEffect(() => {
    load();
    if (!customer) return;
    let stopped = false,
      timer: number;
    async function poll() {
      try {
        const next = await api<Notice[]>("notifications");
        if (stopped) return;
        setNotices(next);
        setPollError(false);
      } catch {
        setPollError(true);
      }
      if (!stopped) timer = window.setTimeout(poll, 10000);
    }
    poll();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, []);
  useEffect(() => {
    if (action) dialog.current?.showModal();
  }, [action]);
  function dismiss() {
    if (busy) return;
    setError("");
    dialog.current?.close();
    open("");
  }
  function show(name: string, p?: Payment) {
    select(p);
    open(name);
    setError("");
    setSuccess("");
  }
  async function run(task: () => Promise<unknown>, message = "") {
    if (busy) return;
    setBusy(true);
    setError("");
    setSuccess("");
    try {
      await task();
      if (message) {
        retry.current = { body: "", key: "" };
        dialog.current?.close();
        open("");
        setSuccess(message);
        await load();
      }
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const data = fields(e);
    run(
      async () => {
        if (action === "New account") return api("accounts", data);
        if (action === "Add beneficiary") return api("beneficiaries", data);
        if (action === "Schedule payment")
          return api("schedules", {
            ...data,
            nextRun: new Date(data.nextRun).toISOString(),
          });
        if (action === "Cancel schedule")
          return api(
            "schedules/" + selected!.id,
            undefined,
            undefined,
            "DELETE",
          );
        const path = selected
          ? "payments/" + selected.id + "/" + action.toLowerCase()
          : "payments";
        const payload = selected ? {} : { ...data, kind: action.toUpperCase() };
        const body = JSON.stringify({ path, payload });
        if (retry.current.body !== body)
          retry.current = { body, key: crypto.randomUUID() };
        return api(path, payload, retry.current.key);
      },
      action === "Cancel schedule"
        ? "Schedule cancelled."
        : action + " successful.",
    );
  }
  async function download() {
    const url = URL.createObjectURL(await api<Blob>("statement"));
    const a = document.createElement("a");
    a.href = url;
    a.download = "ledgerx.csv";
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 10000);
  }
  const names = new Map<string, string>();
  const counts = new Map<string, number>();
  for (const a of accounts) counts.set(a.name, (counts.get(a.name) ?? 0) + 1);
  for (const a of accounts)
    names.set(a.id, counts.get(a.name)! > 1 ? a.name + " · " + a.id.slice(-8) : a.name);
  const name = (id: string) =>
    names.get(id) || payees.find((b) => b.id === id)?.name || id?.slice(-8);
  const route = (p: Payment) => {
    if (!p.targetId) return name(p.accountId);
    const [from, to] = p.originalKind ? [p.targetId, p.accountId] : [p.accountId, p.targetId];
    return name(from) + " → " + name(to);
  };
  const canCorrect = (p: Payment) =>
    p.status === "POSTED" && kinds.includes(label(p.kind)) &&
    names.has(p.accountId) && (p.kind !== "TRANSFER" || names.has(p.targetId));
  const search = query.trim().toLowerCase();
  const filtered = payments.filter((p) =>
    (!filter || filter === p.accountId || filter === p.targetId) &&
    (!kind || kind === p.kind) && (!status || status === p.status) &&
    (!search || [p.id, p.reference, route(p), p.kind, p.amount, money(p.amount)]
      .join(" ").toLowerCase().includes(search))
  );
  // Internal transfers are neutral across all accounts, signed on each account.
  function direction(p: Payment, account = "") {
    const original = p.originalKind || p.kind;
    const includes = (id: string) => account ? account === id : names.has(id);
    const sign = original === "TRANSFER"
      ? Number(includes(p.targetId)) - Number(includes(p.accountId))
      : original === "DEPOSIT" ? 1 : -1;
    return p.originalKind ? -sign : sign;
  }
  const weeks = [0, 0, 0, 0];
  for (const p of payments) {
    const week = 3 - Math.floor((Date.now() - Date.parse(p.createdAt)) / 604800000);
    if (week >= 0 && week < 4 && p.status === "POSTED" && direction(p) < 0)
      weeks[week] += Math.round(p.amount * 100);
  }
  const peak = Math.max(...weeks);
  const upcoming = schedules.find(s => s.status === "ACTIVE");
  const history = (rows: Payment[]) =>
    rows.length ? (
      rows.map((p) => {
        const sign = direction(p, page === "Activity" ? filter : "");
        return (
          <div className="row" key={p.id}>
            <span className="icon">
              {sign > 0 ? <ArrowDownLeft /> : sign < 0 ? <ArrowUpRight /> : <ArrowRightLeft />}
            </span>
            <div className="grow">
              <strong>
                {label(p.kind)} · {route(p)}
              </strong>
              <small>
                {date(p.createdAt)} · {label(p.status)}
              </small>
              {p.reference && <small>{p.reference}</small>}
              {!customer && <small>{p.id}</small>}
            </div>
            <strong className={sign > 0 ? "credit" : ""}>
              {sign > 0 ? "+" : sign < 0 ? "−" : ""}{money(p.amount)}
            </strong>
            {customer && (
              <button aria-description={route(p) + ", " + money(p.amount) + ", " + date(p.createdAt)}
                onClick={() => show("Details", p)}>Details</button>
            )}
          </div>
        );
      })
    ) : (
      <p>{payments.length && page === "Activity" ? "No payments match these filters." : "No payments to display."}</p>
    );
  const alert = error && <p role="alert">{error}</p>;
  const addPayee = (
    <button className="primary" onClick={() => show("Add beneficiary")}>
      <Plus /> Add beneficiary
    </button>
  );
  const newAccount = (
    <button onClick={() => show("New account")}>
      <Plus /> New account
    </button>
  );
  return (
    <>
      <header>
        <div className="bar">
          {brand}
          <nav>
            {pages.map((p) => (
              <button
                key={p}
                aria-current={page === p ? "page" : undefined}
                onClick={() => {
                  if (p === "Activity") resetFilters();
                  go(p);
                  setSuccess("");
                  setError("");
                }}
              >
                {p}
              </button>
            ))}
          </nav>
          <div className="actions">
            {customer && (
              <button
                aria-label="Notifications"
                onClick={() => show("Notifications")}
              >
                <Bell />
                {notices.length || ""}
              </button>
            )}
            <button
              aria-label="Refresh"
              disabled={loading || busy}
              onClick={() => {
                setError("");
                load();
              }}
            >
              <RefreshCw />
            </button>
            <button onClick={logout}>
              <LogOut /> Sign out
            </button>
          </div>
        </div>
      </header>
      <main>
        <div className="heading">
          <h1>{page}</h1>
          <small>
            {user.email.endsWith("@example.invalid") && user.email.startsWith("demo+")
              ? "Aarav Mehta · Demo profile · Simulated funds"
              : user.email + " · " + label(user.role) + " · Simulation"}
          </small>
        </div>
        {signError && <p role="alert">{signError}</p>}
        {!action && alert}
        {success && <p role="status">{success}</p>}
        {pollError && <p role="alert">Notifications unavailable. Retrying…</p>}
        {loading ? (
          <p role="status">Updating ledger…</p>
        ) : loadFailed ? (
          <section className="panel">
            <p role="alert">Couldn’t load the latest ledger data.</p>
            <button onClick={load}>Try again</button>
          </section>
        ) : (
          <>
            {page === "Overview" && (
              <>
                <section className="hero panel">
                  <div>
                    <strong>Combined balance · INR</strong>
                    <h2>
                      {money(
                        accounts.reduce(
                          (sum, a) => sum + Math.round(a.balance * 100),
                          0,
                        ) / 100,
                      )}
                    </h2>
                    <div className="actions">
                      {accounts.length ? (
                        kinds.map((k, i) => (
                          <button
                            className={!i ? "primary" : ""}
                            key={k}
                            onClick={() => show(k)}
                          >
                            {i === 0 ? (
                              <ArrowDownLeft />
                            ) : i === 1 ? (
                              <ArrowUpRight />
                            ) : (
                              <ArrowRightLeft />
                            )}
                            {k}
                          </button>
                        ))
                      ) : (
                        <button
                          className="primary"
                          onClick={() => show("New account")}
                        >
                          <Plus /> Open your first account
                        </button>
                      )}
                    </div>
                  </div>
                  {peak ? (
                    <div className="spending">
                      <small>Money out · Last 28 days</small>
                      <h3>{money(weeks.reduce((a,b) => a+b, 0) / 100)}</h3>
                      <div className="bars">
                        {weeks.map((amount, i) => (
                          <div key={i}>
                            <small>{money(amount / 100)}</small>
                            <div style={{height: 2 + 54 * amount / peak}} />
                            <small>{i === 3 ? "Last 7 days" : (3-i) + "w ago"}</small>
                          </div>
                        ))}
                      </div>
                    </div>
                  ) : illustration}
                </section>
                {upcoming && (
                  <button className="upcoming" onClick={() => go("Schedules")}>
                    <CalendarClock /> Next payment · {name(upcoming.targetId)} · {date(upcoming.nextRun)}
                    <strong>{money(upcoming.amount)} →</strong>
                  </button>
                )}
                <div className="heading">
                  <h2>Accounts</h2>
                  {!!accounts.length && newAccount}
                </div>
                <div className="grid">
                  {accounts.map((a) => (
                    <button
                      className="panel account"
                      key={a.id}
                      onClick={() => {
                        resetFilters(a.id);
                        go("Activity");
                      }}
                    >
                      <strong>{a.name} ↗</strong>
                      <h3>{money(a.balance)}</h3>
                      <small>{a.id}</small>
                    </button>
                  ))}
                </div>
                {!accounts.length && (
                  <p>Open an account to deposit simulated funds.</p>
                )}
              </>
            )}
            {(page === "Overview" || page === "Activity") && (
              <section className="panel">
                <div className="heading">
                  <h2>
                    {page === "Overview"
                      ? "Recent payments"
                      : "Payment history"}
                  </h2>
                  {page === "Overview" ? (
                    <button
                      onClick={() => {
                        resetFilters();
                        go("Activity");
                      }}
                    >
                      View all →
                    </button>
                  ) : (
                    <button disabled={busy} onClick={() => run(download)}>
                      <Download /> Full statement
                    </button>
                  )}
                </div>
                {page === "Activity" && (
                  <>
                    <div className="filters">
                      <label>Search payments
                        <input type="search" placeholder="Name, reference, amount or ID"
                          value={query} onChange={(e) => setQuery(e.target.value)} />
                      </label>
                      <label>Account
                        <select aria-label="Filter account" value={filter} onChange={(e) => setFilter(e.target.value)}>
                          <option value="">All accounts</option>
                          {accounts.map((a) => <option key={a.id} value={a.id}>{name(a.id)}</option>)}
                        </select>
                      </label>
                      <label>Type
                        <select value={kind} onChange={(e) => setKind(e.target.value)}>
                          <option value="">All types</option>
                          {[...kinds, "Refund", "Reverse"].map(k => <option key={k} value={k.toUpperCase()}>{k}</option>)}
                        </select>
                      </label>
                      <label>Status
                        <select value={status} onChange={(e) => setStatus(e.target.value)}>
                          <option value="">All statuses</option>
                          {["POSTED", "REFUNDED", "REVERSED"].map(k => <option key={k} value={k}>{label(k)}</option>)}
                        </select>
                      </label>
                    </div>
                    <div className="heading results">
                      <small aria-live="polite">{filtered.length} of {payments.length} payments · CSV includes all accounts and payments</small>
                      {(query || filter || kind || status) && <button onClick={() => resetFilters()}>Clear filters</button>}
                    </div>
                  </>
                )}
                {history(page === "Overview" ? payments.slice(0, 5) : filtered)}
              </section>
            )}
            {page === "Beneficiaries" && (
              <section className="panel">
                {addPayee}
                {payees.length ? (
                  payees.map((b) => (
                    <div className="row" key={b.id}>
                      <strong>{b.name}</strong>
                      {b.destination}
                    </div>
                  ))
                ) : (
                  <p>Add a simulated destination for external payments.</p>
                )}
              </section>
            )}
            {page === "Schedules" && (
              <section className="panel">
                {accounts.length ? (
                  <button
                    className="primary"
                    onClick={() => show("Schedule payment")}
                  >
                    <CalendarClock /> Schedule payment
                  </button>
                ) : (
                  newAccount
                )}
                {schedules.length ? (
                  schedules.map((s) => (
                    <div className="row" key={s.id}>
                      <div className="grow">
                        <strong>
                          {name(s.accountId)} → {name(s.targetId)}
                        </strong>
                        <small>
                          {label(s.frequency)} · {date(s.nextRun)} ·{" "}
                          {label(s.status)}
                        </small>
                      </div>
                      {money(s.amount)}
                      {s.status === "ACTIVE" && (
                        <button aria-description={name(s.accountId) + ", " + money(s.amount) + ", " + date(s.nextRun)}
                          onClick={() => show("Cancel schedule", s)}>
                          Cancel
                        </button>
                      )}
                    </div>
                  ))
                ) : (
                  <p>No scheduled payments.</p>
                )}
              </section>
            )}
            {ops && page === "Monitoring" && (
              <>
                <div className="grid">
                  {(
                    ["users", "accounts", "payments", "discrepancies"] as const
                  ).map((k) => (
                    <section className="panel" key={k}>
                      {label(k)}
                      <h2>{ops[k]}</h2>
                    </section>
                  ))}
                </div>
                <section className="panel">
                  <h2>Flagged payments</h2>
                  {history(ops.alerts)}
                </section>
              </>
            )}
            {ops && page === "Audit log" && (
              <section className="panel">
                {ops.audit.length
                  ? ops.audit.map((a, i) => (
                      <div key={i} className="row">
                        {a.action}
                        <small>{date(a.createdAt)}</small>
                      </div>
                    ))
                  : "No events yet."}
              </section>
            )}
            {page === "Analysis" && (
              <form
                className="panel"
                onSubmit={(e) => {
                  e.preventDefault();
                  const data = fields(e);
                  setAnalysis(undefined);
                  run(async () =>
                    setAnalysis(await api<Analysis>("ops/analysis", data)),
                  );
                }}
              >
                <label>
                  Ask about flagged transactions
                  <textarea name="question" required maxLength={500} />
                </label>
                <button className="primary" disabled={busy}>
                  {busy ? "Analyzing…" : "Analyze"}
                </button>
                {analysis && (
                  <section aria-live="polite">
                    <h2>Investigation summary</h2>
                    <p>{analysis.summary}</p>
                    <ul>
                      {analysis.indicators.map((v, i) => (
                        <li key={i}>{v}</li>
                      ))}
                    </ul>
                    <strong>{analysis.recommendation}</strong>
                    <small>Advisory only · {analysis.source}</small>
                  </section>
                )}
              </form>
            )}
          </>
        )}
      </main>
      {action && (
        <dialog
          ref={dialog}
          aria-labelledby="action"
          onCancel={(e) => {
            e.preventDefault();
            dismiss();
          }}
        >
          <div className="heading">
            <h2 id="action">{action}</h2>
            <button aria-label="Close" disabled={busy} onClick={dismiss}>
              <X />
            </button>
          </div>
          {action === "Notifications" ? (
            notices.length ? (
              notices.map((n) => (
                <p key={n.id}>
                  {n.message}
                  <small>{date(n.createdAt)}</small>
                </p>
              ))
            ) : (
              <p>No notifications yet.</p>
            )
          ) : action === "Details" && selected ? (
            <>
              <section className="receipt">
                <strong>LedgerX · Simulated payment</strong>
                <h3>{money(selected.amount)}</h3>
                <dl>
                  <dt>Type</dt><dd>{label(selected.kind)}</dd>
                  <dt>Status</dt><dd>{label(selected.status)}</dd>
                  <dt>Date</dt><dd>{date(selected.createdAt)}</dd>
                  <dt>Account</dt><dd>{route(selected)}</dd>
                  {selected.reference && <><dt>Reference</dt><dd>{selected.reference}</dd></>}
                  <dt>Payment ID</dt><dd>{selected.id}</dd>
                </dl>
                <small>Simulation only. No funds moved through a real bank.</small>
              </section>
              <div className="actions">
                <button className="primary" onClick={() => window.print()}>Print / Save PDF</button>
                {canCorrect(selected) && ["Reverse", "Refund"].map((k) => (
                  <button key={k} onClick={() => open(k)}>{k}</button>
                ))}
              </div>
            </>
          ) : action === "External" && !payees.length ? (
            <>
              <p>Add a beneficiary before sending money.</p>
              {addPayee}
            </>
          ) : (
            <form onSubmit={submit} key={action} onChange={() => setError("")}>
              {selected ? (
                <p>
                  {action} {money(selected.amount)} for{" "}
                  {name(selected.accountId)}?
                </p>
              ) : action === "New account" || action === "Add beneficiary" ? (
                <>
                  <label>
                    Name
                    <input name="name" maxLength={80} required />
                  </label>
                  {action === "Add beneficiary" && (
                    <label>
                      Simulated destination
                      <input name="destination" maxLength={120} required />
                    </label>
                  )}
                </>
              ) : (
                <>
                  <label>
                    Account
                    <select name="accountId">
                      {accounts.map((a) => (
                        <option key={a.id} value={a.id}>
                          {name(a.id)} · {money(a.balance)}
                        </option>
                      ))}
                    </select>
                  </label>
                  {action === "External" && (
                    <label>
                      Beneficiary
                      <select name="targetId">
                        {payees.map((p) => (
                          <option key={p.id} value={p.id}>
                            {p.name} · {p.destination}
                          </option>
                        ))}
                      </select>
                    </label>
                  )}
                  {(action === "Transfer" || action === "Schedule payment") && (
                    <label>
                      Destination account ID
                      <input
                        name="targetId"
                        list="accounts"
                        required
                        pattern="[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"
                      />
                      <datalist id="accounts">
                        {accounts.map((a) => (
                          <option key={a.id} value={a.id}>
                            {name(a.id)}
                          </option>
                        ))}
                      </datalist>
                    </label>
                  )}
                  <label>
                    Amount (₹)
                    <input
                      type="number"
                      name="amount"
                      required
                      min="0.01"
                      max="100000"
                      step="0.01"
                    />
                  </label>
                  {action === "Schedule payment" ? (
                    <>
                      <label>
                        First payment (local time)
                        <input type="datetime-local" name="nextRun" required />
                      </label>
                      <label>
                        Frequency
                        <select name="frequency">
                          <option value="ONCE">Once</option>
                          <option value="DAILY">Daily</option>
                          <option value="WEEKLY">Weekly</option>
                        </select>
                      </label>
                    </>
                  ) : (
                    <label>
                      Reference (optional)
                      <input name="reference" maxLength={140} />
                    </label>
                  )}
                </>
              )}
              {alert}
              <button className="primary" disabled={busy}>
                {busy ? "Saving…" : "Confirm"}
              </button>
            </form>
          )}
        </dialog>
      )}
    </>
  );
}
createRoot(document.getElementById("root")!).render(<App />);
