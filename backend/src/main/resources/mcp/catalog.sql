-- Run as a dedicated schema owner in one transaction after generation.sql and drafts.sql.
-- ACLs are provisioned by the operator, never by the MCP principal.
create table mirel_mcp.promarker_reviewer (
    tenant_id varchar(36) not null, scope_id varchar(128) not null,
    login_name name not null, subject_id varchar(36) not null,
    can_approve boolean not null, can_publish boolean not null,
    primary key (tenant_id, scope_id, login_name)
);
create table mirel_mcp.promarker_audience (
    tenant_id varchar(36) not null, scope_id varchar(128) not null,
    subject_id varchar(36) not null, client_id varchar(100) not null references mirel_mcp.oauth2_registered_client(client_id),
    can_generate boolean not null default false,
    primary key (tenant_id, scope_id, subject_id, client_id)
);
create table mirel_mcp.promarker_history (
    event_id bigint generated always as identity primary key,
    tenant_id varchar(36) not null, scope_id varchar(128) not null,
    stencil_id varchar(256) not null, serial varchar(7) not null,
    revision_sha256 varchar(64) not null, previous_serial varchar(7),
    operation text not null check (operation in ('approve','publish','retire','rollback')),
    login_name name not null, actor varchar(36) not null, evidence varchar(512) not null,
    recorded_at timestamptz not null default clock_timestamp(),
    foreign key (tenant_id,stencil_id,serial) references mirel_mcp.promarker_draft
);
create index promarker_events on mirel_mcp.promarker_history(tenant_id,scope_id,stencil_id,event_id desc);

-- Read-only review of a single tenant/scope. The database login identifies the human operator.
create function mirel_mcp.promarker_review(t text, audience text, sid text, ver text)
returns setof mirel_mcp.promarker_draft language sql stable security definer
set search_path = pg_catalog, mirel_mcp, pg_temp as $$
    select d.* from promarker_draft d join promarker_reviewer r using (tenant_id)
    where r.login_name=session_user and r.scope_id=audience and (r.can_approve or r.can_publish)
      and d.tenant_id=t and d.stencil_id=sid and d.serial=ver
$$;
revoke all on function mirel_mcp.promarker_review(text,text,text,text) from public;

-- 'expected' is the currently active serial, or NULL if none. Serialize transitions per scope/stencil.
create function mirel_mcp.promarker_decide(t text, audience text, sid text, ver text, pin text,
    op text, expected text, evidence_ref text) returns bigint
language plpgsql security definer set search_path = pg_catalog, mirel_mcp, pg_temp as $$
declare
    reviewer promarker_reviewer%rowtype;
    draft promarker_draft%rowtype;
    active text;
    event bigint;
begin
    if current_setting('transaction_isolation') <> 'read committed' then
        raise exception 'use read committed';
    end if;
    select * into reviewer from promarker_reviewer where tenant_id=t and scope_id=audience
        and login_name=session_user for share;
    if not found or op is null or op not in ('approve','publish','retire','rollback')
       or (op='approve' and not reviewer.can_approve)
       or (op<>'approve' and not reviewer.can_publish)
       or nullif(btrim(evidence_ref),'') is null then
        raise exception 'decision denied';
    end if;
    perform pg_advisory_xact_lock(hashtextextended(json_build_array(t,audience,sid)::text,0));
    select * into draft from promarker_draft where tenant_id=t and stencil_id=sid and serial=ver
        and revision_sha256=pin;
    if not found or (op='approve' and draft.submitted_by=reviewer.subject_id) then
        raise exception 'revision denied';
    end if;
    select case when operation='retire' then null else serial end into active
        from promarker_history where tenant_id=t and scope_id=audience and stencil_id=sid
        and operation<>'approve' order by event_id desc limit 1;
    if active is distinct from expected then raise exception 'stale publication'; end if;
    if op='retire' then
        if active is distinct from ver then raise exception 'not active'; end if;
    elsif op<>'approve' then
        if active=ver or not exists (select 1 from promarker_history where tenant_id=t and scope_id=audience
            and stencil_id=sid and serial=ver and revision_sha256=pin and operation='approve') then
            raise exception 'approval required';
        end if;
        if (op='rollback') <> exists (select 1 from promarker_history where tenant_id=t and scope_id=audience
            and stencil_id=sid and serial=ver and operation='publish') then
            raise exception 'invalid publication transition';
        end if;
    end if;
    insert into promarker_history(tenant_id,scope_id,stencil_id,serial,revision_sha256,previous_serial,
        operation,login_name,actor,evidence)
        values(t,audience,sid,ver,pin,active,op,session_user,reviewer.subject_id,evidence_ref)
        returning event_id into event;
    return event;
end;
$$;
revoke all on function mirel_mcp.promarker_decide(text,text,text,text,text,text,text,text) from public;

-- The original per-principal grants take precedence, including read-only grants.
create view mirel_mcp.promarker_visible as
with latest as (
    select distinct on (tenant_id,scope_id,stencil_id) * from mirel_mcp.promarker_history
    where operation<>'approve' order by tenant_id,scope_id,stencil_id,event_id desc
), entitled as (
    select tenant_id,subject_id,client_id,stencil_id,serial,revision_sha256,bool_or(can_generate) as generate
    from latest join mirel_mcp.promarker_audience using (tenant_id,scope_id)
    where operation<>'retire' group by tenant_id,subject_id,client_id,stencil_id,serial,revision_sha256
)
select tenant_id,subject_id,client_id,stencil_id,serial,stencil_name,settings_sha256,revision_sha256,
       null::varchar as source_pin from mirel_mcp.mcp_publication
union all
select e.tenant_id,e.subject_id,e.client_id,e.stencil_id,e.serial,e.stencil_id,d.settings_sha256,
       case when e.generate then d.revision_sha256 end,d.revision_sha256
from entitled e join mirel_mcp.promarker_draft d using (tenant_id,stencil_id,serial)
where e.revision_sha256=d.revision_sha256 and not exists (select 1 from mirel_mcp.mcp_publication p
    where (p.tenant_id,p.subject_id,p.client_id,p.stencil_id,p.serial)=
          (e.tenant_id,e.subject_id,e.client_id,e.stencil_id,e.serial));

-- Historical lookup is limited to current audience members of the same distribution scope.
-- Unlike search, this can report an explicitly retired release even when nothing remains visible.
create view mirel_mcp.promarker_revision_state as
with latest as (
    select distinct on (tenant_id,scope_id,stencil_id) * from mirel_mcp.promarker_history
    where operation <> 'approve' order by tenant_id,scope_id,stencil_id,event_id desc
)
select distinct h.tenant_id,a.subject_id,a.client_id,h.stencil_id,h.serial,h.revision_sha256,
       case when l.operation <> 'retire' then l.serial end as active_serial
from mirel_mcp.promarker_history h
join mirel_mcp.promarker_audience a using (tenant_id,scope_id)
join latest l using (tenant_id,scope_id,stencil_id)
where h.operation='publish'
  and not exists (select 1 from mirel_mcp.mcp_publication p
      where p.tenant_id=h.tenant_id and p.subject_id=a.subject_id and p.client_id=a.client_id
        and p.stencil_id=h.stencil_id and p.serial in (h.serial,l.serial));
