-- Optional. Install as schema owner after versions.sql, in one transaction.
-- Only the operator may delegate management. Existing publishers receive no new rights.
alter table mirel_mcp.promarker_reviewer add column manage_audience boolean not null default false;

create table mirel_mcp.promarker_access_event (
    event_id bigint generated always as identity primary key,
    tenant_id varchar(36) not null, scope_id varchar(128) not null,
    actor varchar(36) not null, login_name name not null, recipient varchar(36) not null,
    client_id varchar(100), previous_access text not null, new_access text not null,
    changed_at timestamptz not null default clock_timestamp()
);
create index promarker_access_events on mirel_mcp.promarker_access_event(tenant_id,scope_id,event_id desc);

create view mirel_mcp.promarker_managed with (security_barrier=true) as
select tenant_id, scope_id, subject_id as manager
from mirel_mcp.promarker_reviewer
where login_name=session_user and manage_audience and (can_approve or can_publish);

create view mirel_mcp.promarker_permissions with (security_barrier=true) as
select m.*, a.subject_id as recipient, a.client_id, case when a.can_generate then 'GENERATE' else 'READ' end as access
from mirel_mcp.promarker_managed m join (
    select tenant_id, scope_id, subject_id, null::varchar as client_id, can_generate from mirel_mcp.promarker_web_audience
    union all
    select tenant_id, scope_id, subject_id, client_id, can_generate from mirel_mcp.promarker_audience
) a using(tenant_id,scope_id);

create view mirel_mcp.promarker_permissions_log with (security_barrier=true) as
select m.*, e.event_id, e.actor, e.recipient, e.client_id, e.previous_access, e.new_access, e.changed_at
from mirel_mcp.promarker_managed m join mirel_mcp.promarker_access_event e using(tenant_id,scope_id);

-- Null client means Web. Compare the grant itself and the last event, including a revoke/regrant.
create function mirel_mcp.promarker_set_access(person text,t text,audience text,recipient_id text,
    client text,expected text,requested text,seen bigint) returns bigint
language plpgsql security definer set search_path = pg_catalog, mirel_mcp, pg_temp as $$
declare
    previous text;
    seq bigint;
begin
    if current_setting('transaction_isolation') <> 'read committed' or person=recipient_id or
        recipient_id is null or recipient_id !~ '^[a-zA-Z0-9_.-]{1,36}$' or
        requested is null or requested not in ('NONE','READ','GENERATE') then
        raise exception 'access denied' using errcode='42501';
    end if;
    perform 1 from promarker_reviewer where tenant_id=t and scope_id=audience and subject_id=person
        and login_name=session_user and manage_audience and (can_approve or can_publish) for share;
    if not found then raise exception 'access denied' using errcode='42501'; end if;
    perform pg_advisory_xact_lock(hashtextextended(json_build_array('audience',t,audience)::text,0));
    if client is null then
        select case when can_generate then 'GENERATE' else 'READ' end into previous
        from promarker_web_audience where tenant_id=t and scope_id=audience and subject_id=recipient_id for update;
    else
        select case when can_generate then 'GENERATE' else 'READ' end into previous
        from promarker_audience where tenant_id=t and scope_id=audience and subject_id=recipient_id and client_id=client for update;
    end if;
    previous := coalesce(previous,'NONE');
    select coalesce(max(event_id),0) into seq from promarker_access_event where tenant_id=t and scope_id=audience;
    if seq is distinct from seen or previous is distinct from expected or previous=requested then
        raise exception 'stale access';
    end if;
    if client is null then
        if requested='NONE' then
            delete from promarker_web_audience where tenant_id=t and scope_id=audience and subject_id=recipient_id;
        elsif previous='NONE' then
            insert into promarker_web_audience values(t,audience,recipient_id,requested='GENERATE');
        else
            update promarker_web_audience set can_generate=(requested='GENERATE')
                where tenant_id=t and scope_id=audience and subject_id=recipient_id;
        end if;
    else
        if requested='NONE' then
            delete from promarker_audience where tenant_id=t and scope_id=audience and subject_id=recipient_id and client_id=client;
        elsif previous='NONE' then
            insert into promarker_audience values(t,audience,recipient_id,client,requested='GENERATE');
        else
            update promarker_audience set can_generate=(requested='GENERATE')
                where tenant_id=t and scope_id=audience and subject_id=recipient_id and client_id=client;
        end if;
    end if;
    insert into promarker_access_event(tenant_id,scope_id,actor,login_name,recipient,client_id,previous_access,new_access)
        values(t,audience,person,session_user,recipient_id,client,previous,requested) returning event_id into seq;
    return seq;
end;
$$;
revoke all on function mirel_mcp.promarker_set_access(text,text,text,text,text,text,text,bigint) from public;
