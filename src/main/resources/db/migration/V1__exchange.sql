create table journal (
 symbol text not null,
 seq bigint not null check (seq>0),
 trader text not null,
 request_id uuid not null,
 command text not null,
 receipt text not null,
 accepted timestamptz not null default clock_timestamp(),
 primary key(symbol,seq),
 unique(symbol,trader,request_id)
);
create table executions (
 symbol text not null,
 seq bigint not null,
 ordinal integer not null,
 maker bigint not null,
 price integer not null check(price>0),
 quantity integer not null check(quantity>0),
 aggressor text not null check(aggressor in ('BUY','SELL')),
 primary key(symbol,seq,ordinal),
 foreign key(symbol,seq) references journal,
 foreign key(symbol,maker) references journal
);
create index recent_by_trader on journal(trader,symbol,seq desc);
create table outbox (
 symbol text not null,
 seq bigint not null,
 primary key(symbol,seq),
 foreign key(symbol,seq) references journal
);
create function immutable() returns trigger language plpgsql as $$
begin raise exception 'Exchange history is append only'; end $$;
create trigger keep_journal before update or delete on journal for each row execute function immutable();
create trigger keep_executions before update or delete on executions for each row execute function immutable();
