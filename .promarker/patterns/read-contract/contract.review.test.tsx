import { check, bind, type Requirement } from './read-contract'
import registry from './operations.json'
import React from 'react'
import fs from 'node:fs'
import { afterEach, expect, it, vi } from 'vitest'
import { act, cleanup, render, screen, waitFor, fireEvent } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { apiClient } from './lib/api/client'
import { getUnreadCount } from './lib/api/announcement'
import { NotificationPopover } from './components/header/NotificationPopover'
import { DataBrowserPage } from './features/studio/data/pages/DataBrowserPage'
import { EntityEditPage } from './features/studio/modeler/pages/EntityEditPage'
import { modelerApi } from './features/studio/modeler/api/modelerApi'

// Keep the real clients, state changes, notification badge, field rows and grid column selection.
vi.mock('@/stores/authStore', () => ({useAuthStore: {getState: () => ({tokens: null})}}))
vi.mock('@/features/home/components/NotificationList', () => ({NotificationList: () => null}))
vi.mock('react-router-dom', () => ({useParams: () => ({entityId: 'sample'})}))
vi.mock('./features/studio/layouts', () => ({StudioLayout: ({children}: any) => children}))
vi.mock('./features/studio/components', () => ({StudioContextBar: () => null}))
vi.mock('./features/studio/components/StudioNavigation', () => ({StudioNavigation: () => null}))
vi.mock('./features/studio/modeler/components/ModelerTree', () => ({ModelerTree: () => null}))
vi.mock('./features/studio/modeler/components/layout/ModelerPropertyPanel', () => ({ModelerPropertyPanel: () => null}))
vi.mock('@mirel/ui', () => {
  const passthrough = ({children}: any) => children
  const toast = vi.fn()
  return {
    useToast: () => ({toast}), cn: () => '', Button: 'button', Input: 'input',
    Popover: passthrough, PopoverTrigger: passthrough, PopoverContent: () => null,
    DataTable: ({columns}: any) => <output data-testid="columns">{JSON.stringify(columns.map((c: any) => c.accessorKey))}</output>
  }
})

const read = (name: string) => JSON.parse(fs.readFileSync('../../backend/' + name + '.json', 'utf8'))
const original = apiClient.defaults.adapter
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  apiClient.defaults.adapter = original
})

const notice: Requirement = ['count', 'integer']
const model: Requirement = ['data.fields', 'array']

function noticeTransport(body: any) {
  const urls: string[] = []
  apiClient.defaults.adapter = async config => {
    urls.push(apiClient.getUri(config))
    return {status: 200, statusText: 'OK', data: JSON.stringify(body), headers: {}, config}
  }
  return urls
}
for (const n of [0, 1, 99, 100]) {
  it('unread count ' + n + ' reaches the notification badge', async () => {
    const body = read('notice-' + n)
    const urls = noticeTransport(body)
    expect(check(body, notice)).toBe(n)
    const received = await getUnreadCount()
    expect(check(received, notice)).toBe(n)
    expect(bind(registry,'notice.unread').compare(urls[0],body,received)).toBe(n)
    const cache = new QueryClient({defaultOptions:{queries:{retry:false}}})
    render(<QueryClientProvider client={cache}><NotificationPopover /></QueryClientProvider>)
    await waitFor(() => expect(cache.getQueryData(['unread-count'])).toEqual(body))
    await waitFor(() => expect(screen.getByRole('button',{name:'通知'}).textContent).toBe(n===0?'':n>99?'99+':String(n)))
    expect(urls).toEqual(Array(2).fill('/mapi/api/announcements/unread-count'))
    cache.clear()
  })
}

function studioTransport(body: any, choices:unknown = read('choices-1')) {
  const seen: string[] = []
  vi.stubGlobal('fetch', async (url: string) => {
    seen.push(url)
    if (url === '/mapi/api/studio/models/sample') return Response.json(body)
    if (url === '/mapi/api/studio/models') return Response.json(choices)
    if (url.startsWith('/mapi/api/studio/data/sample?')) return Response.json({records:[], total:0})
    throw Error('Unexpected URL ' + url)
  })
  return seen
}
for (const [name, bad, reason] of [
  ['missing',undefined,'missing'],['null',null,'wrong type'],['string','1','wrong type'],['object',{},'wrong type']
] as const) {
  it('detects ' + name + ' in the count after transport', async () => {
    noticeTransport({count:bad})
    expect(() => check(JSON.parse(JSON.stringify({count:bad})), notice)).toThrow(reason)
    const received = await getUnreadCount()
    expect(() => check(received, notice)).toThrow(reason)
  })
  it('detects ' + name + ' in the list after transport', async () => {
    studioTransport({data:{fields:bad}})
    const received = await modelerApi.listModel('sample')
    expect(() => check(received, model)).toThrow(reason)
  })
}
it('rejects misplaced keys and invalid field identifiers', () => {
  expect(() => check({data:{count:1}},notice)).toThrow('missing')
  expect(() => check({data:{modelers:[]}},model)).toThrow('missing')
  expect(() => check({pk:{}},['pk.fieldId','text'])).toThrow('missing')
  expect(() => check({pk:{fieldId:42}},['pk.fieldId','text'])).toThrow('wrong type')
})

class CatchRender extends React.Component<{children:React.ReactNode}> {
  state = {failure:''}
  static getDerivedStateFromError(error: Error) { return {failure: error.message} }
  render() {return this.state.failure ? <output data-testid="failure">{this.state.failure}</output> : this.props.children}
}
for (const size of [0,1]) {
  for (const mode of ['current','rename','project']) {
    for (const page of ['browser','edit']) {
      it([page,mode,size].join(' '), async () => {
        const body = read('model-' + size)
        const seen = studioTransport(body)
        const result = await modelerApi.listModel('sample')
        expect(check(result,model)).toEqual(check(body,model))
        expect(result.data.fields).toHaveLength(size)
        expect(result.data.modelers).toBeUndefined()
        const detail = bind(registry,'studio.detail')
        expect(()=>detail.compare(seen[0],body,result)).toThrow('missing data.modelers')
        if (size) {
          expect(check(result.data.fields[0],['pk.fieldId','text'])).toBe('itemId')
          expect(result.data.fields[0].fieldId).toBeUndefined()
        }
        // Counterfactuals alter only the client result in this isolated test.
        const transformed = vi.fn()
        if (mode !== 'current') {
          const actual = modelerApi.listModel.bind(modelerApi)
          vi.spyOn(modelerApi,'listModel').mockImplementation(async id => {
            const response = await actual(id)
            const fields = check(response,model) as any[]
            const modelers = fields.map(f => mode==='rename' ? f :
              {...f, fieldId:check(f,['pk.fieldId','text']), modelId:check(f,['pk.modelId','text'])})
            const verify = () => detail.compare(seen[0], body, {data:{modelers}})
            transformed(modelers, verify)
            return {data:{...response.data, modelers}}
          })
        }
        if (mode==='current') vi.spyOn(console,'error').mockImplementation(() => {})
        render(<CatchRender>{page==='browser'?<DataBrowserPage/>:<EntityEditPage/>}</CatchRender>)
        if (page==='browser') {
          await screen.findByRole('option',{name:'Sample'})
          fireEvent.change(screen.getByRole('combobox'),{target:{value:'sample'}})
        }
        await waitFor(()=>expect(seen.filter(url=>url==='/mapi/api/studio/models/sample').length).toBeGreaterThan(1))
        if (mode !== 'current') {
          await waitFor(()=>expect(transformed).toHaveBeenCalled())
          const verify = transformed.mock.calls[0][1]
          if (size && mode==='rename') expect(verify).toThrow('missing modelId')
          else expect(verify()).toEqual(size ? [['sample','itemId']] : [])
        }
        if (mode==='current') {
          const failure = await screen.findByTestId('failure')
          expect(failure.textContent).toContain(page==='browser'?'filter':'length')
        } else if (page==='browser') {
          const columns = await screen.findByTestId('columns')
          expect(JSON.parse(columns.textContent!)).toEqual(size===0?[]:[mode==='rename'?'recordData.undefined':'recordData.itemId'])
        } else if (size) {
          await screen.findByText('Sample field')
          expect(screen.getAllByRole('cell')[1].textContent).toBe(mode==='rename'?'':'itemId')
        } else {
          await screen.findByText(/フィールドが定義されていません/)
          expect(screen.queryByTestId('failure')).toBeNull()
        }
      })
    }
  }
}

const choices = bind(registry,'studio.choices')
for (const size of [0,1,2]) {
  it('choices through the real selector ' + size, async () => {
    const raw = read('choices-' + size)
    const seen = studioTransport(null,raw)
    const received = await modelerApi.listModels()
    const pairs = [['sample','Sample'],['alpha','Alpha']].slice(0,size)
    expect(choices.compare(seen[0],raw,received)).toEqual(pairs)
    // Await the component's own request, including the empty result.
    const request = vi.spyOn(modelerApi,'listModels')
    render(<DataBrowserPage />)
    expect(request).toHaveBeenCalledTimes(1)
    await act(async () => { await request.mock.results[0].value })
    expect(seen).toEqual(['/mapi/api/studio/models','/mapi/api/studio/models'])
    const options = screen.getAllByRole('option') as HTMLOptionElement[]
    expect(options[0].value).toBe('')
    expect(options.slice(1).map(o=>[o.value,o.textContent])).toEqual(pairs)
  })
}

for (const [label,raw] of [['absent',{}],['null',{data:null}]] as const) {
  it('empty fallback conceals ' + label, async () => {
    const seen = studioTransport(null,raw)
    const received = await modelerApi.listModels()
    expect(received.data.models).toEqual([])
    expect(()=>choices.compare(seen[0],raw,received)).toThrow(label==='absent'?'missing data':'wrong type data')
  })
}
for (const [label,patch,reason] of [
  ['missing ID',{modelId:undefined},'missing modelId'],
  ['numeric name',{modelName:42},'wrong type modelName']
] as const) {
  it('bad second choice ' + label, async () => {
    const body = read('choices-2')
    Object.assign(body.data[1],patch)
    const raw = JSON.parse(JSON.stringify(body))
    const seen = studioTransport(null,raw)
    const result = await modelerApi.listModels()
    expect(()=>choices.compare(seen[0],raw,result)).toThrow('source[1] Error: '+reason)
  })
}

for (const [label,modify,reason] of [
  ['order',(rows:any[])=>rows.reverse(),'different values or order'],
  ['dropped row',(rows:any[])=>rows.pop(),'different values or order'],
  ['mismatched text',(rows:any[])=>{rows[1].text=rows[0].text},'different values or order'],
  ['missing target',(rows:any[])=>{delete rows[1].value},'target[1] Error: missing value']
] as const) {
  it('rejects choice mismatch ' + label, async () => {
    const raw = read('choices-2')
    const seen = studioTransport(null,raw)
    const result = await modelerApi.listModels()
    modify(result.data.models)
    expect(()=>choices.compare(seen[0],raw,result)).toThrow(reason)
  })
}

it('rejects wrong request destination',()=>{
  expect(()=>choices.compare('/mapi/mapi/api/studio/models',{data:[]},{data:{models:[]}})).toThrow('wrong URL')
})
it('loads another operation from data without adding dispatch code',()=>{
  const copy = structuredClone(registry)
  copy.operations.push({id:'other',url:'/other',source:'box',target:'items',kind:'array',columns:1})
  copy.columns.push({operation:'other',source:'id',target:'key',kind:'integer'})
  expect(bind(copy,'other').compare('/other',{box:[{id:0}]},{items:[{key:0}]})).toEqual([[0]])
})
it('rejects missing operation',()=>expect(()=>bind(registry,'other')).toThrow('unknown operation'))
for (const [reason,breakRegistry] of [
  ['duplicate or missing operation',(r:any)=>r.operations.push(r.operations[0])],
  ['orphan column',(r:any)=>r.columns.push({...r.columns[0],operation:'missing'})],
  ['column count',(r:any)=>r.columns.pop()],
  ['duplicate column',(r:any)=>{r.columns[3].target=r.columns[2].target}],
  ['unknown type',(r:any)=>{r.operations[0].kind='boolean'}],
  ['invalid path',(r:any)=>{r.columns[1].source='pk..id'}]
] as const) {
  it('registry rejects ' + reason,()=>{
    const copy = structuredClone(registry)
    breakRegistry(copy)
    expect(()=>bind(copy,'studio.choices')).toThrow(reason)
  })
}
