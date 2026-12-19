// Only for McpBrowserTest's disposable application and loopback frontend.
const { chromium } = require('../../packages/e2e/node_modules/@playwright/test')
const { createHash, randomBytes, X509Certificate } = require('node:crypto')
const { readFileSync } = require('node:fs')
const assert = require('node:assert/strict')
const path = require('node:path')
const { pathToFileURL } = require('node:url')
const [issuer, port, user] = process.argv.slice(2)
const root = path.resolve(__dirname, '../../apps/frontend-v3')
const callback = 'http://127.0.0.1:8765/callback'
const origin = new URL(issuer).origin
const resource = issuer + '/mcp'
let step = 'setup'

async function probe() {
  assert.match(issuer, /^https:\/\/127\.0\.0\.1:\d+\/mipla2$/)
  assert.match(port, /^\d+$/)
  process.env.VITE_BACKEND_URL = 'http://127.0.0.1:' + port
  const { createServer } = await import(pathToFileURL(path.join(root, 'node_modules/vite/dist/node/index.js')))
  const cert = readFileSync(process.env.NODE_EXTRA_CA_CERTS)
  const key = readFileSync(process.env.MCP_TLS_KEY)
  const publicKey = new X509Certificate(cert).publicKey.export({ type:'spki', format:'der' })
  const pin = createHash('sha256').update(publicKey).digest('base64')
  const server = await createServer({ root, logLevel: 'silent', server: {
    https: { cert, key },
    proxy: {
      '^/\\.well-known/oauth-protected-resource/mipla2/mcp$': {
        target: process.env.VITE_BACKEND_URL, changeOrigin: true, rewrite: p => '/mipla2' + p,
      },
      '^/\\.well-known/oauth-authorization-server/mipla2$': {
        target: process.env.VITE_BACKEND_URL, changeOrigin: true,
        rewrite: () => '/mipla2/.well-known/oauth-authorization-server',
      },
    },
    host: '127.0.0.1', port: Number(new URL(origin).port), strictPort: true, hmr: false, watch: null,
  } })
  let browser
  try {
    await server.listen()
    browser = await chromium.launch({args:['--ignore-certificate-errors-spki-list=' + pin], channel: process.env.MCP_BROWSER_CHANNEL || 'msedge', headless: true})
    let page = await browser.newPage({viewport: {width: 390, height: 844}})
    page.on('response', response => {
      if (response.status() >= 400) console.log('HTTP', response.status(), new URL(response.url()).pathname)
    })
    page.setDefaultTimeout(20000)
    let result
    const isolate = page => page.route('**/*', route => {
      const url = new URL(route.request().url())
      if (url.origin === origin) return route.continue()
      if (url.origin + url.pathname === callback) {
        result = url.searchParams
        return route.fulfill({body:'ok', contentType:'text/plain'})
      }
      return route.abort()
    })
    await isolate(page)
    const verifier = randomBytes(48).toString('base64url')
    const state = randomBytes(24).toString('hex')
    const params = new URLSearchParams({client_id:'mirel-cli', redirect_uri:callback,
      scope:'promarker:generate', resource, response_type:'code', state, code_challenge_method:'S256',
      code_challenge:createHash('sha256').update(verifier).digest('base64url')})
    step = 'TLS discovery'
    const metadata = await page.request.get(origin + '/.well-known/oauth-protected-resource/mipla2/mcp',
      {headers:{'X-Forwarded-Host':'outside.invalid'}})
    assert.equal(metadata.status(), 200)
    assert.equal((await metadata.json()).resource, resource)
    const as = await page.request.get(origin + '/.well-known/oauth-authorization-server/mipla2')
    assert.equal(as.status(), 200)
    assert.equal((await as.json()).token_endpoint, issuer + '/oauth2/token')
    step = 'guest protection'
    assert.equal((await page.request.get(issuer + '/mcp/connections')).status(), 401)
    step = 'login'
    await page.goto(issuer + '/oauth2/authorize?' + params)
    await page.waitForURL(u => u.pathname === '/login' && u.searchParams.has('mcp'))
    const resume = issuer + '/mcp/resume?id=' + new URL(page.url()).searchParams.get('mcp')
    await page.locator('#password-login-toggle').click()
    await page.locator('#usernameOrEmail').fill(user)
    await page.locator('#password').fill(process.env.MCP_BROWSER_PASSWORD)
    step = 'password and resume'
    const login = page.waitForResponse(r => new URL(r.url()).pathname === '/mapi/auth/login')
    await page.locator('#password').press('Enter')
    assert.equal((await login).status(), 200)
    await page.locator('select[name=tenant]').waitFor()
    for (const name of ['accessToken','refreshToken']) {
      const cookie = (await page.context().cookies()).find(c => c.name === name)
      assert(cookie?.secure && cookie.httpOnly && cookie.sameSite === 'Lax')
    }
    assert.equal((await page.request.get(resume, {maxRedirects:0})).status(), 410)
    step = 'consent'
    await page.locator('select[name=tenant]').selectOption(user)
    const select = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/oauth2/authorize'))
    await page.getByText('このテナントで続ける').click()
    assert.equal((await select).status(), 302)
    step = 'approve'
    await page.getByText('許可する', {exact:true}).click()
    await page.waitForURL(u => u.origin + u.pathname === callback)
    assert(result?.get('code') && result.get('state') === state)
    step = 'exchange'
    const reply = await page.request.post(issuer + '/oauth2/token', {form:{
      client_id:'mirel-cli', grant_type:'authorization_code', redirect_uri:callback,
      resource, code:result.get('code'), code_verifier:verifier,
    }})
    assert.equal(reply.status(), 200)
    step = 'MCP tool access'
    const token = (await reply.json()).access_token
    assert(token)
    const search = bearer => page.request.post(resource, {
      headers: {Accept: 'application/json, text/event-stream', ...(bearer ? {Authorization:'Bearer ' + bearer} : {})},
      data: {jsonrpc:'2.0', id:1, method:'tools/call', params:{name:'promarker_search', arguments:{query:''}}},
    })
    assert.equal((await search()).status(), 401)
    const found = await search(token)
    assert.equal(found.status(), 200)
    const results = await found.text()
    assert(results.includes('Live Boundary') && results.includes('python-boundary') && !results.includes('hello-world'))
    const describe = await page.request.post(resource, {
      headers: {Accept: 'application/json, text/event-stream', Authorization:'Bearer ' + token},
      data: {jsonrpc:'2.0', id:2, method:'tools/call', params:{name:'promarker_describe',
        arguments:{id:'/live/boundary', serial:'261218A'}}},
    })
    assert.equal(describe.status(), 200)
    const detail = await describe.text()
    assert(detail.includes('Title') && !detail.includes('private-default'))
    step = 'generation'
    const generated = await page.request.post(resource, {
      headers: {Accept: 'application/json, text/event-stream', Authorization:'Bearer ' + token},
      data: {jsonrpc:'2.0', id:3, method:'tools/call', params:{name:'promarker_generate',
        arguments:{id:'/live/boundary', serial:'261218A', inputs:{field:'World'}}}},
    })
    assert.equal(generated.status(), 200)
    assert((await generated.text()).includes('archiveBase64'))
    if (process.env.MCP_TEST_PYTHON) {
      step = 'MCP SDK and workspace'
      await new Promise((resolve, reject) => {
        const child = require('node:child_process').spawn(process.env.MCP_TEST_PYTHON,
          ['-I', path.join(__dirname,'check_generation.py')], {
            stdio:['ignore','inherit','inherit'], timeout:60000,
            env:{PATH:process.env.PATH, MIREL_MCP_URL:resource, MIREL_MCP_TOKEN:token,
              MCP_TEST_SOURCE:process.env.MCP_TEST_SOURCE, SSL_CERT_FILE:process.env.NODE_EXTRA_CA_CERTS},
          })
        child.on('error', reject)
        child.on('exit', code => code === 0 ? resolve() : reject(new Error('SDK failed')))
      })
    }
    step = 'disconnect'
    await page.goto(issuer + '/mcp/connections')
    await page.getByText('接続を解除').click()
    await page.getByText('接続はありません。').waitFor()
    assert.equal((await search(token)).status(), 401)
    step = 'OTP login'
    await page.context().close()
    page = await browser.newPage()
    page.setDefaultTimeout(20000)
    result = null
    await isolate(page)
    await page.goto(issuer + '/oauth2/authorize?' + params)
    await page.locator('#email').fill(user + '@example.invalid')
    await page.getByText('認証コードを送信', {exact:true}).click()
    await page.locator('#otpCode').waitFor()
    const input = require('node:readline').createInterface({ input:process.stdin })
    const [otp] = await require('node:events').once(input, 'line')
    input.close()
    assert(/^\d{6}$/.test(otp))
    await page.locator('#otpCode').fill(otp)
    await page.locator('#otpCode').press('Enter')
    step = 'OTP resume'
    await page.locator('select[name=tenant]').selectOption(user)
    await page.getByText('このテナントで続ける').click()
    step = 'deny after disconnect'
    const denied = page.waitForResponse(r => r.request().method() === 'POST' && r.url().endsWith('/oauth2/authorize'))
    await page.getByText('拒否する', {exact:true}).click()
    assert.equal((await denied).status(), 302)
    await page.waitForURL(u => u.origin + u.pathname === callback)
    assert(result?.get('error') === 'access_denied' && !result.has('code'))
    console.log('MCP_BROWSER_OK')
  } finally {
    await browser?.close()
    await server.close()
    process.stdin.pause()
  }
}
probe().catch(error => {
  if (step === 'setup') console.error(error.message.slice(0,350))
  console.error('Browser test failed at', step, error.name, error.code || '', error.actual ?? '', error.expected ?? '')
  process.exitCode = 1
})
