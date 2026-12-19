-- Install as owner, in one transaction after web-review.sql. No default publication policy.
create table mirel_mcp.promarker_policy (
    tenant_id varchar(36) not null, operation text not null,
    workflow text not null check (workflow in ('ON','OFF')),
    primary key (tenant_id,operation)
);
create table mirel_mcp.promarker_work (
    tenant_id varchar(36) not null, subject_id varchar(36) not null, stencil_id varchar(256) not null,
    version uuid not null, serial varchar(7) not null check (serial ~ '^[0-9]{6}[A-Z]$'),
    files bytea not null check (octet_length(files) between 1 and 2097152),
    saved_at timestamptz not null default clock_timestamp(),
    primary key(tenant_id,subject_id,stencil_id)
);
-- Web access does not imply an OAuth grant, or vice versa.
create table mirel_mcp.promarker_web_audience (
    tenant_id varchar(36) not null, scope_id varchar(128) not null, subject_id varchar(36) not null,
    can_generate boolean not null default false, primary key(tenant_id,scope_id,subject_id)
);
create view mirel_mcp.promarker_web_visible as
with latest as (
    select distinct on (tenant_id,scope_id,stencil_id) * from mirel_mcp.promarker_history
    where operation <> 'approve' order by tenant_id,scope_id,stencil_id,event_id desc
)
select tenant_id, a.subject_id, 'web'::text as client_id, stencil_id, serial, stencil_id as stencil_name,
       d.settings_sha256, case when bool_or(a.can_generate) then d.revision_sha256 end as revision_sha256,
       d.revision_sha256 as source_pin
from latest l join mirel_mcp.promarker_web_audience a using (tenant_id,scope_id)
join mirel_mcp.promarker_draft d using (tenant_id,stencil_id,serial,revision_sha256)
where l.operation <> 'retire'
group by tenant_id,a.subject_id,stencil_id,serial,d.settings_sha256,d.revision_sha256;

create view mirel_mcp.promarker_destinations with (security_barrier=true) as
select r.tenant_id, r.subject_id, r.scope_id, r.can_publish, p.workflow
from mirel_mcp.promarker_reviewer r left join mirel_mcp.promarker_policy p
  on r.tenant_id=p.tenant_id and p.operation='promarker.publish'
where r.login_name=session_user and (r.can_approve or r.can_publish);

-- Protect legacy SQL publish/rollback too. Neither an earlier approval nor a missing policy grants access.
create function mirel_mcp.promarker_require_off() returns trigger
language plpgsql security definer set search_path = pg_catalog, mirel_mcp, pg_temp as $$
begin
    perform 1 from promarker_policy where tenant_id=new.tenant_id and operation='promarker.publish'
        and workflow='OFF' for share;
    if not found then raise exception 'publication blocked'; end if;
    return new;
end;
$$;
revoke all on function mirel_mcp.promarker_require_off() from public;
create trigger enforce_publication before insert on mirel_mcp.promarker_history
    for each row when (new.operation in ('publish','rollback')) execute function mirel_mcp.promarker_require_off();

-- Only grant to dedicated Web publisher logins. No client-supplied approval, policy or actor override.
create function mirel_mcp.promarker_publish(person text,t text,audience text,sid text,ver text,
    pin text,expected text,seen bigint) returns bigint
language plpgsql security definer set search_path = pg_catalog, mirel_mcp, pg_temp as $$
declare
    seq bigint;
    transition text;
begin
    if current_setting('transaction_isolation') <> 'read committed' then raise exception 'use read committed'; end if;
    perform 1 from promarker_reviewer where tenant_id=t and scope_id=audience
        and login_name=session_user and subject_id=person and can_publish for share;
    if not found then raise exception 'publication denied'; end if;
    perform pg_advisory_xact_lock(hashtextextended(json_build_array(t,audience,sid)::text,0));
    select case when published then 'rollback' else 'publish' end into transition
        from promarker_queue where subject_id=person and tenant_id=t and scope_id=audience and stencil_id=sid
        and serial=ver and revision_sha256=pin and last_event=seen and active_serial is not distinct from expected
        and active_serial is distinct from ver;
    if not found then raise exception 'stale publication'; end if;
    insert into promarker_history(tenant_id,scope_id,stencil_id,serial,revision_sha256,previous_serial,
        operation,login_name,actor,evidence)
        values(t,audience,sid,ver,pin,expected,transition,session_user,person,'promarker.publish/OFF')
        returning event_id into seq;
    return seq;
end;
$$;
revoke all on function mirel_mcp.promarker_publish(text,text,text,text,text,text,text,bigint) from public;
