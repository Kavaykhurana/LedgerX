create table users (
 id uuid primary key, email varchar(254) unique not null,
 password_hash varchar(100), role varchar(20) not null default 'CUSTOMER'
 check(role in ('CUSTOMER','ADMIN','COMPLIANCE'))
);
create table accounts (
 id uuid primary key, user_id uuid not null references users, name varchar(120) not null,
 balance numeric(19,2) not null default 0 check(balance>=0 and balance<'Infinity'),
 version bigint not null default 0, unique(user_id,id)
);
create table payments (
 id uuid primary key, user_id uuid not null, idempotency_key uuid not null,
 kind varchar(16) not null check(kind in ('DEPOSIT','WITHDRAWAL','EXTERNAL','TRANSFER','REVERSE','REFUND')),
 account_id uuid not null, target_id uuid,
 amount numeric(19,2) not null check(amount>0 and amount<=100000),
 created_at timestamptz not null default clock_timestamp(),
 status varchar(16) not null default 'POSTED' check(status in ('POSTED','REVERSED','REFUNDED')),
 reference varchar(140), original_id uuid unique references payments,
 foreign key(user_id,account_id) references accounts(user_id,id),
 unique(user_id,idempotency_key),
 check((kind in ('REVERSE','REFUND'))=(original_id is not null)),
 check((kind in ('EXTERNAL','TRANSFER'))=(target_id is not null)),
 check(account_id<>target_id)
);
create index payments_history on payments(user_id, created_at desc);
create index payments_alerts on payments(created_at desc) where amount>=50000;

-- Signed legs. A null account represents the simulator's clearing account.
create table postings (
 payment_id uuid not null references payments, account_id uuid references accounts,
 amount numeric(19,2) not null check(amount<>0), primary key(payment_id,amount)
);
create index postings_account on postings(account_id);
create function verify_legs() returns trigger language plpgsql as $$
begin
 if (select count(*)<>2 or sum(amount)<>0 or max(amount)<>(select amount from payments where id=new.payment_id)
     from postings where payment_id=new.payment_id) then
   raise exception 'Invalid journal pair' using errcode='23514';
 end if;
 return null;
end $$;
create constraint trigger balanced after insert on postings deferrable initially deferred
 for each row execute function verify_legs();
create function require_legs() returns trigger language plpgsql as $$
begin
 if not exists(select from postings where payment_id=new.id) then
   raise exception 'Missing journal pair' using errcode='23514';
 end if;
 return null;
end $$;
create constraint trigger journal_required after insert on payments deferrable initially deferred
 for each row execute function require_legs();

create table outbox (
 payment_id uuid primary key references payments, created_at timestamptz not null default now(),
 sent_at timestamptz
);
create index outbox_pending on outbox(created_at) where sent_at is null;
create table notifications (
 id uuid primary key default gen_random_uuid(), user_id uuid not null references users,
 payment_id uuid not null references payments, message varchar(255) not null,
 created_at timestamptz not null default clock_timestamp(), unique(payment_id,user_id)
);
create index notifications_history on notifications(user_id,created_at desc);
create table audit (
 id bigint generated always as identity primary key, user_id uuid references users,
 action varchar(255) not null, created_at timestamptz not null default clock_timestamp(),
 digest bytea not null
);
create function audit_hash(previous bytea, actor uuid, event text, stamp timestamptz)
 returns bytea language sql immutable as $$
 select sha256(coalesce(previous,''::bytea)||convert_to(coalesce(actor::text,'system')||'|'||
 extract(epoch from stamp)::text||'|'||event,'UTF8'))
$$;
create view audit_violations as
 select id from (select *,lag(digest) over(order by id) as previous from audit) a
 where digest<>audit_hash(previous,user_id,action,created_at);
create function immutable_record() returns trigger language plpgsql as $$
begin
 raise exception 'Append-only history' using errcode='23514';
end $$;
create trigger immutable_journal before update or delete on postings for each row execute function immutable_record();
create trigger immutable_audit before update or delete on audit for each row execute function immutable_record();
