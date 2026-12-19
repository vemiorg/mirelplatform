-- Optional, after catalog.sql. Install as schema owner. No new rights for the MCP login.
create view mirel_mcp.promarker_queue with (security_barrier=true) as
select r.subject_id, r.scope_id, r.can_approve, r.can_publish,
       d.tenant_id, d.stencil_id, d.serial, d.revision_sha256, d.submitted_at, d.submitted_by,
       d.source_ref, d.request_sha256, d.output_sha256,
       coalesce(h.last_event,0) as last_event, h.approved, h.published,
       case when live.operation <> 'retire' then live.serial end as active_serial
from mirel_mcp.promarker_reviewer r join mirel_mcp.promarker_draft d using (tenant_id)
cross join lateral (
    select max(event_id) as last_event,
        count(*) filter (where operation='approve' and serial=d.serial and revision_sha256=d.revision_sha256)>0 as approved,
        count(*) filter (where operation='publish' and serial=d.serial)>0 as published
    from mirel_mcp.promarker_history where tenant_id=d.tenant_id and scope_id=r.scope_id and stencil_id=d.stencil_id
) h
left join lateral (
    select serial, operation from mirel_mcp.promarker_history
    where tenant_id=d.tenant_id and scope_id=r.scope_id and stencil_id=d.stencil_id and operation<>'approve'
    order by event_id desc limit 1
) live on true
where r.login_name=session_user and (r.can_approve or r.can_publish);

create view mirel_mcp.promarker_review_log with (security_barrier=true) as
select r.subject_id, h.tenant_id, h.scope_id, h.stencil_id, h.event_id, h.operation,
       h.serial, h.actor, h.evidence, h.recorded_at
from mirel_mcp.promarker_reviewer r join mirel_mcp.promarker_history h using (tenant_id,scope_id)
where r.login_name=session_user and (r.can_approve or r.can_publish);

-- Lock in the same order as promarker_decide. Check the latest event too (including ABA and double approval).
create function mirel_mcp.promarker_web_decide(person text, t text, audience text, sid text, ver text,
        pin text, op text, expected text, evidence_ref text, seen bigint) returns bigint
language plpgsql security definer set search_path = pg_catalog, mirel_mcp, pg_temp as $$
begin
    perform 1 from promarker_reviewer where tenant_id=t and scope_id=audience
        and login_name=session_user and subject_id=person for share;
    if not found or op is null or op not in ('approve','publish') then raise exception 'decision denied'; end if;
    perform pg_advisory_xact_lock(hashtextextended(json_build_array(t,audience,sid)::text,0));
    if not exists (select 1 from promarker_queue where subject_id=person and tenant_id=t and scope_id=audience
        and stencil_id=sid and serial=ver and last_event=seen and (op<>'approve' or not approved)) then
        raise exception 'stale review';
    end if;
    return promarker_decide(t,audience,sid,ver,pin,op,expected,evidence_ref);
end;
$$;
revoke all on function mirel_mcp.promarker_web_decide(text,text,text,text,text,text,text,text,text,bigint) from public;
