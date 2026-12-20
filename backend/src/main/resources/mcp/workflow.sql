-- Optional, after versions.sql. Run in one transaction as schema owner.
-- Grant only the required functions to a dedicated delivery login (never MCP or Web accounts).
alter table mirel_mcp.promarker_history add column workflow_execution uuid unique;
create table mirel_mcp.promarker_workflow_receipt (
    execution_id uuid primary key,
    tenant_id varchar(36) not null, case_id uuid not null, actor varchar(36) not null,
    scope_id varchar(128) not null, stencil_id varchar(256) not null, serial varchar(7) not null,
    pin varchar(64) not null, expected varchar(7), seen bigint not null,
    event_id bigint unique references mirel_mcp.promarker_history,
    unique(tenant_id,case_id)
);

-- No session variable, client flag or evidence string can relax the legacy OFF-only gate.
create or replace function mirel_mcp.promarker_require_off() returns trigger
language plpgsql security definer set search_path=pg_catalog,mirel_mcp,pg_temp as $$
begin
    perform 1 from promarker_policy where tenant_id=new.tenant_id and operation='promarker.publish'
        and workflow=case when new.workflow_execution is null then 'OFF' else 'ON' end for share;
    if not found then raise exception 'publication blocked'; end if;
    if new.workflow_execution is not null and not exists (
        select 1 from promarker_workflow_receipt where execution_id=new.workflow_execution
        and tenant_id=new.tenant_id and actor=new.actor and scope_id=new.scope_id
        and stencil_id=new.stencil_id and serial=new.serial and pin=new.revision_sha256
        and expected is not distinct from new.previous_serial and event_id is null
    ) then raise exception 'workflow receipt missing'; end if;
    return new;
end;
$$;

create function mirel_mcp.workflow_result(t text, ticket uuid, execution uuid) returns bigint
language plpgsql security definer set search_path=pg_catalog,mirel_mcp,pg_temp as $$
begin
    perform pg_advisory_xact_lock(hashtextextended(execution::text,1));
    return (select event_id from promarker_workflow_receipt
        where tenant_id=t and case_id=ticket and execution_id=execution);
end;
$$;

create function mirel_mcp.workflow_publish(t text, ticket uuid, execution uuid, person text, reviewer text,
    audience text, sid text, ver text, fingerprint text, previous text, observed bigint) returns bigint
language plpgsql security definer set search_path=pg_catalog,mirel_mcp,pg_temp as $$
declare
    transition text;
    active text;
    seq bigint;
    prior promarker_workflow_receipt%rowtype;
begin
    if current_setting('transaction_isolation') <> 'read committed' then raise exception 'use read committed'; end if;
    perform pg_advisory_xact_lock(hashtextextended(execution::text,1));
    select * into prior from promarker_workflow_receipt where execution_id=execution;
    if found then
        if (prior.tenant_id,prior.case_id,prior.actor,prior.scope_id,prior.stencil_id,prior.serial,
            prior.pin,prior.expected,prior.seen) is distinct from
           (t,ticket,person,audience,sid,ver,fingerprint,previous,observed)
           then raise exception 'receipt mismatch'; end if;
        return prior.event_id;
    end if;
    perform 1 from promarker_reviewer where tenant_id=t and scope_id=audience
        and login_name::text=reviewer and subject_id=person and can_publish for share;
    if not found then raise exception 'permission lost'; end if;
    perform pg_advisory_xact_lock(hashtextextended(json_build_array(t,audience,sid)::text,0));
    perform 1 from promarker_draft where tenant_id=t and stencil_id=sid
        and serial=ver and revision_sha256=fingerprint for share;
    if not found then raise exception 'invalid revision'; end if;
    select case when operation<>'retire' then serial end into active from promarker_history
        where tenant_id=t and scope_id=audience and stencil_id=sid and operation<>'approve'
        order by event_id desc limit 1;
    select coalesce(max(event_id),0),case when count(*) filter(where operation='publish' and serial=ver)>0
        then 'rollback' else 'publish' end into seq,transition from promarker_history
        where tenant_id=t and scope_id=audience and stencil_id=sid;
    if active is distinct from previous or seq is distinct from observed or active=ver
        then raise exception 'stale publication'; end if;
    insert into promarker_workflow_receipt(execution_id,tenant_id,case_id,actor,scope_id,stencil_id,serial,pin,expected,seen)
        values(execution,t,ticket,person,audience,sid,ver,fingerprint,previous,observed);
    insert into promarker_history(tenant_id,scope_id,stencil_id,serial,revision_sha256,previous_serial,
        operation,login_name,actor,evidence,workflow_execution)
        values(t,audience,sid,ver,fingerprint,previous,transition,session_user,person,
            'promarker.publish/ON case='||ticket,execution) returning event_id into seq;
    update promarker_workflow_receipt set event_id=seq where execution_id=execution;
    return seq;
end;
$$;
revoke all on function mirel_mcp.workflow_result(text,uuid,uuid) from public;
revoke all on function mirel_mcp.workflow_publish(text,uuid,uuid,text,text,text,text,text,text,text,bigint) from public;


-- Optional policy delegation is explicitly provisioned by the schema owner.
create table mirel_mcp.workflow_policy_admin (
    tenant_id varchar(36) not null, subject_id varchar(36) not null, primary key(tenant_id,subject_id)
);
create table mirel_mcp.workflow_policy_log (
    tenant_id varchar(36) not null, subject_id varchar(36) not null, previous text, selected text not null,
    changed_at timestamptz not null default clock_timestamp()
);
create function mirel_mcp.workflow_policy(t text, person text, expected text, selected text) returns text
language plpgsql security definer set search_path=pg_catalog,mirel_mcp,pg_temp as $$
declare
    prior text;
begin
    perform 1 from workflow_policy_admin where tenant_id=t and subject_id=person for share;
    if not found then raise exception 'policy denied'; end if;
    perform pg_advisory_xact_lock(hashtextextended(t,2));
    select workflow into prior from promarker_policy where tenant_id=t and operation='promarker.publish' for update;
    if selected is null then return coalesce(prior,'UNSET'); end if;
    if selected not in ('ON','OFF') or expected is distinct from coalesce(prior,'UNSET')
        then raise exception 'invalid policy change'; end if;
    insert into promarker_policy values(t,'promarker.publish',selected)
        on conflict (tenant_id,operation) do update set workflow=excluded.workflow;
    insert into workflow_policy_log(tenant_id,subject_id,previous,selected) values (t,person,prior,selected);
    return selected;
end;
$$;
revoke all on function mirel_mcp.workflow_policy(text,text,text,text) from public;
