-- Amounts are millionths of a dollar. What a question may cost is held first and replaced by what it did cost.
create table spending (
    day   date primary key,
    held  bigint not null,
    spent bigint not null
);

create table asked (
    day       date    not null,
    trader_id bigint  not null,
    questions integer not null,
    primary key (day, trader_id)
);
