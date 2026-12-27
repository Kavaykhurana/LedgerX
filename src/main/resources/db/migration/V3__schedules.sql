create table beneficiaries (
    id uuid primary key,
    user_id uuid not null references users(id),
    name varchar(80) not null,
    destination varchar(120) not null,
    unique (user_id, destination)
);

create table schedules (
    id uuid primary key,
    user_id uuid not null references users(id),
    account_id uuid not null references accounts(id),
    target_id uuid not null references accounts(id),
    amount numeric(19,2) not null check (amount between 0.01 and 100000),
    next_run timestamptz not null,
    frequency varchar(10) not null check (frequency in ('ONCE','DAILY','WEEKLY')),
    status varchar(12) not null check (status in ('ACTIVE','COMPLETED','CANCELLED','FAILED')),
    version bigint not null default 0,
    foreign key(user_id,account_id) references accounts(user_id,id),
    check (target_id <> account_id)
);
create index schedules_due on schedules(next_run,id) where status='ACTIVE';
create index schedules_user on schedules(user_id,next_run);
