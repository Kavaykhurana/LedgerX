alter table users add column google_subject varchar(255) unique;

create table refresh_sessions (
    token_hash bytea primary key,
    family uuid not null,
    user_id uuid not null references users(id),
    expires_at timestamptz not null,
    spent boolean not null default false
);
create index refresh_family on refresh_sessions(family);
create index refresh_expiry on refresh_sessions(expires_at);
