// Retained from the two-operation trial. No operation identifiers in this module.
type Requirement = [string, 'integer' | 'array' | 'text']
function check(value: unknown, [path, kind]: Requirement) {
  let item = value
  for (const part of path.split('.')) {
    if (!item || typeof item !== 'object' || !Object.hasOwn(item, part)) throw Error('missing ' + path)
    item = (item as any)[part]
  }
  const ok = kind === 'array' ? Array.isArray(item) : kind === 'integer' ?
    Number.isInteger(item) && Number(item) >= 0 : typeof item === 'string' && item.length > 0
  if (!ok) throw Error('wrong type ' + path)
  return item
}

type Operation = {id:string, url:string, source:string, target:string, kind:string, columns:number}
type Column = {operation:string, source:string, target:string, kind:string}
type Registry = {operations:Operation[], columns:Column[]}
type Field = {source:Requirement, target:Requirement}

function field(row: {source:string,target:string,kind:string}): Field {
  const valid = (s:string) => typeof s==='string' && /^[a-zA-Z_]\w*(\.[a-zA-Z_]\w*)*$/.test(s)
  if (!valid(row.source) || !valid(row.target)) throw Error('invalid path')
  if (row.kind!=='integer' && row.kind!=='text' && row.kind!=='array') throw Error('unknown type')
  return {source:[row.source,row.kind],target:[row.target,row.kind]}
}

function bind(registry:Registry, id:string) {
  const ids = new Set<string>()
  for (const op of registry.operations) {
    if (!op.id || ids.has(op.id)) throw Error('duplicate or missing operation')
    ids.add(op.id)
    if (!op.url.startsWith('/') || !Number.isInteger(op.columns) || op.columns < 0) throw Error('invalid operation')
    field(op)
    const cols = registry.columns.filter(c=>c.operation===op.id)
    if (cols.length!==op.columns || (op.kind==='array')!==(cols.length>0)) throw Error('column count')
    for (const key of ['source','target'] as const) {
      if (new Set(cols.map(c=>c[key])).size!==cols.length) throw Error('duplicate column')
    }
  }
  for (const c of registry.columns) {
    if (!ids.has(c.operation)) throw Error('orphan column')
    field(c)
  }
  const op = registry.operations.find(o=>o.id===id)
  if (!op) throw Error('unknown operation')
  const root = field(op)
  const columns = registry.columns.filter(c=>c.operation===id).map(field)
  function values(body:unknown, side:'source'|'target') {
    const value = check(body,root[side])
    if (!Array.isArray(value)) return value
    return value.map((entry,index)=>columns.map(c=>{
      try { return check(entry,c[side]) }
      catch (error) { throw Error(side+'['+index+'] '+String(error)) }
    }))
  }
  function compare(url:string, body:unknown, result:unknown) {
    if (url!==op.url) throw Error('wrong URL')
    const provided = values(body,'source')
    const received = values(result,'target')
    if (JSON.stringify(provided)!==JSON.stringify(received)) throw Error('different values or order')
    return received
  }
  return {compare}
}

export {check, bind}
export type {Requirement}
