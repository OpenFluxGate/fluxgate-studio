/* Synthetic local browser QA only. Never connect this harness to a real service. */
const assert = require('node:assert/strict');
const { mkdir, readFile, writeFile } = require('node:fs/promises');
const { spawn } = require('node:child_process');
const { randomBytes } = require('node:crypto');
const { createRequire } = require('node:module');
const { crc32 } = require('node:zlib');
const appRequire = createRequire(process.cwd() + '/package.json');
const { encode } = appRequire('next-auth/jwt');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE);
const playwrightVersion = require(process.env.PLAYWRIGHT_MODULE + '/package.json').version;
const origin = 'http://127.0.0.1:3173';
const output = process.env.VISUAL_OUTPUT || 'visual-results';
const secret = randomBytes(32).toString('hex');
const mcpAddress = 'https://mcp.example.com/mcp';
const results = [];
const failures = [];
const browserDiagnostics = [];
const privateEndpointChecks = [];
const privatePaths = ['/api/monitoring/live', '/api/monitoring/top-rejected-private'];
const maskedClient = {k: 'ip#0123456789abcdef01234567', kind: 'ip', label: 'ip:masked'};
const maskedRanking = {ruleSetId: 'qa-fixture', key: 'user:ma****ed', k: 'user#89abcdef0123456789abcdef', masked: true};
let server;
let browser;
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
const emptyPage = { content: [], page: 0, size: 50, totalElements: 0 };
const rule = { id: 'qa-rule', name: 'Synthetic QA rule', enabled: true, scope: 'PER_IP', keyStrategyId: 'ip', onLimitExceedPolicy: 'REJECT_REQUEST', bands: [{windowSeconds: 60, capacity: 30, label: 'QA only'}], ruleSetId: 'qa-fixture', tags: ['synthetic'], attributes: {}, version: 0 };
function fixture(path, params, mode, admin) {
  const now = Math.floor(Date.now() / 60000) * 60000;
  const to = Number(params.get('to')) || now;
  const from = Number(params.get('from')) || to - 5 * 60000;
  const buckets = Array.from({length: 5}, (_, i) => ({start: from + i * 60000, allowed: mode === 'empty' ? 0 : 20 + i * 3, rejected: mode === 'empty' ? 0 : i % 2}));
  const total = buckets.reduce((n, b) => n + b.allowed + b.rejected, 0);
  const rejected = buckets.reduce((n, b) => n + b.rejected, 0);
  const set = {ruleSetId: 'qa-fixture', total, rejected, rejectRate: total ? rejected / total : 0, lastDecisionAt: mode === 'empty' ? null : to - 1000, trend: buckets.map(b => b.rejected)};
  if (path === '/api/me') return { username: 'qa-fixture', name: 'SYNTHETIC QA', roles: [admin ? 'ADMIN' : 'USER'], canWrite: admin };
  if (path === '/api/settings/menus' && admin) return {version: 0, admin: ['overview', 'rules', 'keys', 'events', 'audit', 'settings'], user: ['overview', 'rules', 'settings']};
  if (path === '/api/monitoring/timeseries') return {window: '5m', from, to, bucketMillis: 60000, buckets};
  if (path === '/api/monitoring/overview') return {window: '5m', from, to, total, rejected, rejectRate: total ? rejected / total : 0, ruleSets: [set]};
  if (path === '/api/monitoring/live') {
    const serverTime = Date.now();
    const windowStart = Math.floor(serverTime / 5000) * 5000 - 5000;
    return {serverTime, windowMillis: 5000, windows: mode === 'empty' ? [] : [{
      source: 'events', instance: 'synthetic-events', ruleSetId: 'qa-fixture', windowStart, windowMillis: 5000,
      allowed: 20, rejected: 2,
      keys: [{...maskedClient, allowed: 20, rejected: 2, minRemaining: 0, capacity: 30}],
      others: {allowed: 0, rejected: 0},
      endpoints: [{path: '/api/{segment}', method: 'GET', allowed: 20, rejected: 2}],
      samples: [{timestamp: windowStart + 1000, k: maskedClient.k, kind: maskedClient.kind, allowed: false, remainingTokens: 0, capacity: 30}],
    }]};
  }
  if (path === '/api/monitoring/top-rejected-private') return mode === 'empty' ? [] : [{...maskedRanking, rejected: 2, lastRejectedAt: to - 1000}];
  if (path === '/api/monitoring/top-rejected') return mode === 'empty' ? [] : [{ruleSetId: 'qa-fixture', key: admin ? 'synthetic-key-not-a-real-user' : 'synthetic***', masked: !admin, rejected: 2, lastRejectedAt: to - 1000}];
  if (path === '/api/dashboard/stats') return {totalRules: 1, activeRules: 1, disabledRules: 0, totalRuleSets: 1, lastUpdated: new Date(to).toISOString()};
  if (path === '/api/rules') return params.has('page') ? {...emptyPage, content: [rule], totalElements: 1} : [rule];
  if (path === '/api/keys/transforms') return ['none', 'sha256'];
  if (path === '/api/rule-set-status') return {published: false, deniedKeys: 0};
  if (path === '/api/audit') return emptyPage;
  if (path === '/api/events') return {
    items: mode === 'empty' ? [] : [{
      id: params.has('cursor') ? 'synthetic-page-two' : 'synthetic-page-one',
      occurredAt: to - 1000,
      ruleSetId: 'synthetic-events-' + 'long-rule-set-'.repeat(8),
      ruleId: params.has('cursor') ? 'synthetic-second-page' : 'synthetic-first-page',
      allowed: params.get('outcome') === 'ALLOW', remainingTokens: 0, retryAfterMillis: 1000,
      key: 'DO-NOT-RENDER-KEY', clientIp: 'DO-NOT-RENDER-IP', attributes: {secret:'DO-NOT-RENDER-SECRET'},
    }],
    nextCursor: mode === 'empty' || params.has('cursor') ? null : 'opaque+/=cursor',
  };

  throw new Error('Unmocked API path: ' + path);
}
async function contextFor(width, locale, theme, admin = true, timezoneId) {
  const context = await browser.newContext({timezoneId, viewport: {width, height: 900}, locale: locale === 'ko' ? 'ko-KR' : 'en-US', reducedMotion: 'reduce', serviceWorkers: 'block'});
  context.setDefaultTimeout(10000);
  context.setDefaultNavigationTimeout(15000);
  context.on('page', page => {
    page.on('pageerror', error => browserDiagnostics.push({kind:'exception',url:page.url(),message:error.stack || error.message}));
    page.on('console', message => { if(message.type()==='error') browserDiagnostics.push({kind:'console',message:message.text()}); });
    page.on('response', response => { if(response.status()>=400) browserDiagnostics.push({kind:'http',status:response.status(),url:response.url()}); });
  });
  const token = await encode({secret, token: {sub: 'synthetic-qa', name: 'SYNTHETIC QA', expiresAt: Math.floor(Date.now()/1000)+3600}, maxAge: 3600});
  await context.addCookies([{name: 'next-auth.session-token', value: token, url: origin, httpOnly: true, sameSite: 'Lax'}, {name: 'studio_locale', value: locale, url: origin}]);
  await context.addInitScript(({mode, allowedOrigin}) => {
    // Init scripts also run in opaque about:blank documents; only seed our fixture.
    if (location.origin === allowedOrigin) localStorage.setItem('studio-color-mode', mode);
  }, {mode: theme, allowedOrigin: origin});
  let mode = 'normal';
  let privateFailure = null;
  const unexpected = [];
  const eventRequests = [];
  const privateRequests = [];
  await context.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.origin !== origin) { unexpected.push('External request: '+url.origin); await route.abort(); return; }
    if (url.pathname === '/api/auth/session') {await route.fulfill({json: {user: {name: 'SYNTHETIC QA'}, expires: new Date(Date.now()+3600000).toISOString()}});return;}
    if (url.pathname.startsWith('/api/proxy/')) {
      const path = url.pathname.slice('/api/proxy'.length);
      if (path === '/api/events') eventRequests.push(Object.fromEntries(url.searchParams));
      if (route.request().method() !== 'GET') { unexpected.push('Unexpected write: '+path);await route.fulfill({status: 405,json:{message:'No writes in visual QA'}});return; }
      if (privatePaths.includes(path)) privateRequests.push({path, outcome: privateFailure?.path === path ? privateFailure.outcome : mode});
      if (privateFailure?.path === path) {
        if (privateFailure.outcome === 'network') await route.abort('failed');
        else await route.fulfill({status: privateFailure.outcome, json: {message: privateFailure.outcome === 503 ? 'Live rollup is warming up' : 'Not found'}});
        return;
      }
      if ((mode === 'error' && path !== '/api/me') || (mode === 'counts-error' && path === '/api/monitoring/overview')) {await route.fulfill({status:path === '/api/events' ? 500 : 503,json:{message:'Synthetic QA failure'}});return;}
      try {await route.fulfill({json:fixture(path,url.searchParams,mode,admin)});} catch(error) {unexpected.push(error.message);await route.fulfill({status:500,json:{message:error.message}});}
      return;
    }
    await route.continue();
  });
  return {context, setMode: value => {mode=value;}, setPrivateFailure: value => {privateFailure=value;}, unexpected, eventRequests, privateRequests};
}
async function capture(page, name) {
  await page.evaluate(() => {
    if (document.getElementById('qa-fixture-label')) return;
    const label = document.createElement('div');
    label.id = 'qa-fixture-label';label.textContent = 'SYNTHETIC UI QA · NOT PRODUCTION DATA';
    Object.assign(label.style,{position:'fixed',bottom:'0',left:'0',zIndex:'9999',font:'10px monospace',background:'#111',color:'#fff',padding:'3px 8px',pointerEvents:'none'});
    document.body.append(label);
  });
  await page.screenshot({path: output+'/'+name+'.png',fullPage:true});
  const dimensions = await page.evaluate(() => {
    const main=document.querySelector('#main');
    return {viewport:innerWidth,document:document.documentElement.scrollWidth,mainClient:main?.clientWidth,mainScroll:main?.scrollWidth};
  });
  assert.ok(dimensions.document <= dimensions.viewport + 1, name+' document horizontal overflow '+JSON.stringify(dimensions));
  assert.ok(dimensions.mainScroll <= dimensions.mainClient + 1, name+' main horizontal overflow '+JSON.stringify(dimensions));
  results.push({name,dimensions});
}
/** An address that opens a prepared change, written as the MCP server writes it. */
function preparedAddress(kind, parts) {
  const check = crc32([kind, ...parts.map(([name, value]) => name + '=' + value)].join('\n')).toString(16).padStart(8, '0');
  return origin + '/rules/' + kind + '?' + new URLSearchParams([...parts, ['check', check]]);
}
/** Scrolls a prepared change to its end, as somebody does who reads it, and waits until it can be saved. */
async function readToTheEnd(dialog, save) {
  await dialog.getByRole('note').evaluate(note => note.nextElementSibling.scrollIntoView({block:'nearest'}));
  await dialog.getByRole('button', {name:save, exact:true, disabled:false}).waitFor();
}
async function scenario(name, run) {console.log('Scenario:',name);try {await run();} catch(error) {failures.push({name,error:error.stack});console.error(name,error.message);}}
(async()=>{
  await mkdir(output,{recursive:true});
  server=spawn(process.execPath,['node_modules/next/dist/bin/next','start','-H','127.0.0.1','-p','3173'],{env:{...process.env,NEXTAUTH_URL:origin,NEXTAUTH_SECRET:secret,ADMIN_API_URL:'http://127.0.0.1:9',NEXT_PUBLIC_API_URL:'http://127.0.0.1:9',KEYCLOAK_ISSUER:'http://127.0.0.1:9/qa',KEYCLOAK_CLIENT_ID:'qa-only',KEYCLOAK_CLIENT_SECRET:'qa-only',STUDIO_MCP_PUBLIC_URL:mcpAddress,STUDIO_CONSOLE_URL:origin},stdio:['ignore','inherit','inherit']});
  let ready=false;for(let i=0;i<60;i++){try{const r=await fetch(origin+'/login');if(r.ok){ready=true;break;}}catch{}await delay(500);}
  assert.ok(ready,'Local Next server did not start');
  browser=await chromium.launch();
  for(const width of [360,390,768,1280])for(const locale of ['en','ko'])for(const theme of ['dark','light']){
    const name=width+'-'+locale+'-'+theme;
    await scenario(name,async()=>{
      const fixtureContext=await contextFor(width,locale,theme);
      try{
        const page=await fixtureContext.context.newPage();const errors=[];page.on('pageerror',e=>errors.push({url:page.url(),message:e.message}));
        for(const screen of ['overview','rules','keys','audit','events','ai-apps']){
          await page.goto(origin+'/'+screen+'?refresh=off',{waitUntil:'networkidle'});
          assert.ok(!page.url().includes('/login'),'Unexpected login redirect');
          await page.screenshot({path: output+'/'+name+'-'+screen+'-before-check.png',fullPage:true});
          await page.locator('#main h1').first().waitFor();await delay(250);
          if(screen==='overview'){
            await page.locator('.uplot canvas').first().waitFor();
            assert.equal(await page.locator('[data-chart-load-error]').count(),0,'Normal locale chart failure');
          }
          if (screen === 'events' && width < 768) {
            const row = page.getByRole('button', { name: /synthetic-first-page/ });
            const inspector = page.locator('#event-inspector');
            assert.ok((await inspector.boundingBox()).y >= (await row.boundingBox()).y);
            await row.focus();
            await page.keyboard.press('Space');
            await inspector.waitFor({state: 'hidden'});
            await page.keyboard.press('Enter');
            await inspector.waitFor();
          }
          await capture(page,name+'-'+screen);
          assert.deepEqual(errors,[],name+' / '+screen+' browser exceptions');
        }
        assert.deepEqual(errors,[],'Browser exceptions');assert.deepEqual(fixtureContext.unexpected,[],'Requests escaped fixture');
      }finally{await fixtureContext.context.close();}
    });
  }
  await scenario('empty-error-stale-recovery',async()=>{
    const f=await contextFor(1280,'en','dark');
    try{
      const page=await f.context.newPage();
      f.setMode('empty');await page.goto(origin+'/overview?refresh=off',{waitUntil:'networkidle'});await page.getByText('No decisions in the selected range.',{exact:true}).first().waitFor();await capture(page,'state-empty');
      f.setMode('error');await page.reload({waitUntil:'networkidle'});await page.getByText('Could not load this panel.',{exact:true}).first().waitFor();await capture(page,'state-error');
      f.setMode('normal');await page.reload({waitUntil:'networkidle'});await delay(250);
      f.setMode('error');await page.getByRole('button',{name:'Refresh',exact:true}).click();await page.getByText('Refresh failed. Displayed values are from the last successful response.',{exact:true}).first().waitFor();await capture(page,'state-stale');
      await page.getByRole('button',{name:/Decisions Panel menu/}).click();await page.getByRole('menuitem',{name:'View',exact:true}).click();await page.getByRole('dialog').getByText('Refresh failed. Displayed values are from the last successful response.',{exact:true}).waitFor();await capture(page,'state-stale-expanded');await page.keyboard.press('Escape');
      f.setMode('normal');await page.getByRole('button',{name:'Refresh',exact:true}).click();await page.getByText('Refresh failed. Displayed values are from the last successful response.',{exact:true}).first().waitFor({state:'hidden'});
      assert.deepEqual(f.unexpected,[]);
    }finally{await f.context.close();}
  });
  for (const [width, locale, theme] of [[1280, 'en', 'dark'], [1280, 'ko', 'light'], [360, 'ko', 'dark'], [360, 'en', 'light']]) {
    const name = 'sample-' + width + '-' + locale + '-' + theme;
    await scenario(name, async () => {
      const f = await contextFor(width, locale, theme, false);
      const text = locale === 'en'
        ? {show: 'Show sample data', hide: 'Turn sample off', on: 'This is sample data, not real traffic.', ended: 'A real decision was recorded, so the sample data was turned off.', refresh: 'Refresh', marked: 'Decisions · Sample data', menu: 'Panel menu', view: 'View', csv: 'Download CSV'}
        : {show: '샘플 보기', hide: '샘플 끄기', on: '실제 트래픽이 아닌 샘플 데이터입니다.', ended: '실제 판정이 기록되어 샘플 데이터를 껐습니다.', refresh: '새로고침', marked: '판정 · 샘플 데이터', menu: '패널 메뉴', view: '크게 보기', csv: 'CSV 내려받기'};
      try {
        const page = await f.context.newPage();
        const show = page.getByRole('button', {name: text.show, exact: true}), hide = page.getByRole('button', {name: text.hide, exact: true});
        f.setMode('empty');
        await page.goto(origin + '/overview?refresh=off', {waitUntil: 'networkidle'});
        await show.waitFor();
        assert.equal(await page.getByText(text.on).count(), 0, 'The sample must wait for the button');
        await show.click();
        await hide.waitFor();
        await page.getByText(text.on).waitFor();
        await page.waitForFunction(() => /[1-9][\d,]{3,}/.test(document.querySelector('#main').innerText));
        await capture(page, name + '-on');
        // An enlarged panel hides the notice, and a file leaves the page. Both carry the mark themselves.
        const menu = page.getByRole('button', {name: text.marked + ' ' + text.menu, exact: true});
        await menu.click();
        await page.getByRole('menuitem', {name: text.view, exact: true}).click();
        await page.getByRole('dialog', {name: text.marked}).waitFor();
        await page.keyboard.press('Escape');
        await menu.click();
        const file = page.waitForEvent('download');
        await page.getByRole('menuitem', {name: text.csv, exact: true}).click();
        assert.equal((await file).suggestedFilename(), text.marked + '.csv');
        // The choice outlives a reload, but only as long as there is nothing real to show.
        await page.reload({waitUntil: 'networkidle'});
        await hide.click();
        await show.waitFor();
        assert.equal(await page.getByText(text.on).count(), 0, 'The sample must be gone after the button');
        await show.click();
        await hide.waitFor();
        if (name === 'sample-1280-en-dark') {
          // Nobody asks for a fixed range again, so only the question about the last day ends the sample.
          const end = Math.floor(Date.now() / 60000) * 60000 - 7200000;
          await page.goto(origin + '/overview?refresh=off&ruleSet=login-api&from=' + (end - 3600000) + '&to=' + end, {waitUntil: 'networkidle'});
          await hide.waitFor();
          f.setMode('normal');
          await page.getByText(text.ended).waitFor({timeout: 20000});
          await page.waitForURL(url => !/^[0-9]+$/.test(url.searchParams.get('from') ?? ''));
        } else if (name === 'sample-1280-ko-light') {
          // A range that reaches up to now stays, and it is read again although the refresh is off.
          await page.goto(origin + '/overview?refresh=off&ruleSet=login-api&from=now-6h&to=now', {waitUntil: 'networkidle'});
          await hide.waitFor();
          const again = page.waitForRequest(request => /\/monitoring\/overview\?window=6h/.test(request.url()), {timeout: 25000});
          f.setMode('normal');
          await page.getByText(text.ended).waitFor({timeout: 20000});
          await again;
          await page.waitForURL(url => !url.searchParams.has('ruleSet'));
          assert.equal(new URL(page.url()).searchParams.get('from'), 'now-6h');
        } else {
          await page.locator('#variable-rule-set').click();
          await page.getByRole('option', {name: 'login-api', exact: true}).click();
          await page.waitForURL(/ruleSet=login-api/);
          f.setMode('normal');
          await page.getByRole('button', {name: text.refresh, exact: true}).click();
          await page.getByText(text.ended).waitFor();
        }
        assert.equal(await hide.count() + await show.count(), 0, 'A real decision must end the sample');
        // No panel stays empty because of a rule set that only the sample has.
        await page.waitForURL(url => !url.searchParams.has('ruleSet'));
        await page.locator('section[aria-labelledby="row-ruleSets"]').getByText('qa-fixture', {exact: true}).first().waitFor();
        await capture(page, name + '-ended');
        f.setMode('empty');
        await page.reload({waitUntil: 'networkidle'});
        await show.waitFor();
        assert.equal(await hide.count(), 0, 'The sample must not come back by itself');
        assert.deepEqual(f.unexpected, []);
      } finally {await f.context.close();}
    });
  }
  for (const path of privatePaths) for (const outcome of [404, 503, 'network']) for (const admin of [true, false]) for (const theme of ['light', 'dark']) {
    const name = 'private-' + path.split('/').pop() + '-' + outcome + '-' + (admin ? 'admin' : 'viewer') + '-' + theme;
    await scenario(name, async () => {
      const f = await contextFor(admin ? 1280 : 390, 'en', theme, admin);
      const errors = [];
      try {
        f.setPrivateFailure({path, outcome});
        const page = await f.context.newPage();
        page.on('pageerror', error => errors.push(error.message));
        await page.goto(origin + '/overview?refresh=off', {waitUntil: 'networkidle'});
        const live = page.locator('section[aria-labelledby="row-live"]');
        const ranking = page.locator('[data-panel]').filter({has: page.getByRole('heading', {name: 'Most rejected keys', exact: true})});
        const failed = path === privatePaths[0] ? live : ranking;
        await failed.getByText('Could not load this panel.', {exact: true}).first().waitFor();
        await page.locator('.uplot canvas').first().waitFor();
        if (path === privatePaths[0]) await ranking.getByText(maskedRanking.key, {exact: false}).waitFor();
        else await live.locator('canvas').first().waitFor();
        assert.ok(f.privateRequests.some(request => request.path === path && request.outcome === outcome), 'Failure was not exercised');
        assert.ok(f.privateRequests.some(request => request.path !== path && request.outcome === 'normal'), 'Independent private endpoint was not exercised');
        assert.equal(await page.locator('[data-chart-load-error]').count(), 0, 'Private endpoint failure escaped its panel');
        assert.equal(await page.locator('#main h1').count(), 1);
        assert.deepEqual(errors, [], 'Private endpoint failure caused a page exception');
        await capture(page, name + '-error');
        f.setPrivateFailure(null);
        await failed.getByRole('button', {name: 'Retry', exact: true}).first().click();
        await failed.getByText('Could not load this panel.', {exact: true}).first().waitFor({state: 'hidden'});
        await live.locator('canvas').first().waitFor();
        await ranking.getByText(maskedRanking.key, {exact: false}).waitFor();
        assert.ok(f.privateRequests.some(request => request.path === path && request.outcome === 'normal'), 'Retry did not recover the failed endpoint');
        assert.deepEqual(errors, []);
        assert.deepEqual(f.unexpected, []);
        await capture(page, name + '-recovered');
        privateEndpointChecks.push({name, path, outcome, admin, theme, requests: f.privateRequests, pageErrors: errors, recovered: true});
      } finally { await f.context.close(); }
    });
  }
  await scenario('tooltip-viewport-and-focus',async()=>{
    for(const width of [360,1280]){
      const f=await contextFor(width,'en','dark');
      try{
        const page=await f.context.newPage();
        await page.goto(origin+'/overview?refresh=off',{waitUntil:'networkidle'});
        const anchors=page.locator('#main header span[tabindex="0"]');
        assert.ok(await anchors.count()>0,'No tooltip anchors tested');
        for(let i=0;i<await anchors.count();i++){
          await anchors.nth(i).scrollIntoViewIfNeeded();
          await anchors.nth(i).focus();
          const tip=page.getByRole('tooltip');
          await tip.waitFor();
          const rect=await tip.boundingBox();
          assert.ok(rect && rect.x>=0 && rect.x+rect.width<=width,'Tooltip outside viewport');
          await page.keyboard.press('Escape');
          await tip.waitFor({state:'hidden'});
          await anchors.nth(i).evaluate(el=>el.blur());
        }
        await anchors.first().hover();
        await page.getByRole('tooltip').waitFor();
        await page.keyboard.press('Escape');
        await page.getByRole('tooltip').waitFor({state:'hidden'});
        await capture(page,'tooltip-focus-'+width);
        assert.deepEqual(f.unexpected,[]);
      }finally{await f.context.close();}
    }
  });
  await scenario('invalid-browser-locale-isolated',async()=>{
    const f=await contextFor(1280,'en','dark');
    try{
      await f.context.addInitScript(()=>Object.defineProperty(navigator,'language',{configurable:true,get:()=> 'en-US@posix'}));
      const page=await f.context.newPage();const errors=[];page.on('pageerror',e=>errors.push({url:page.url(),message:e.message}));
      await page.goto(origin+'/overview?refresh=off',{waitUntil:'networkidle'});
      await page.locator('#main h1').first().waitFor();
      await page.locator('[data-chart-load-error]').first().waitFor();
      assert.equal(await page.locator('#main').count(),1);
      assert.deepEqual(errors,[],'Locale failure escaped chart');
      assert.deepEqual(f.unexpected,[]);
      await capture(page,'invalid-browser-locale');
    }finally{await f.context.close();}
  });
  await scenario('rules-search-review-keyboard',async()=>{
    for (const width of [390, 1280]) {
      const f = await contextFor(width, 'en', width === 390 ? 'light' : 'dark');
      try {
        const page = await f.context.newPage();
        f.setMode('counts-error');
        await page.goto(origin + '/rules', {waitUntil:'networkidle'});
        await page.getByText('Rule-set rejection counts could not be loaded.').waitFor();
        await page.getByText('– rejected in 24 hours').waitFor();
        f.setMode('normal');
        await page.getByRole('button', {name:'Retry', exact:true}).click();
        await page.getByText('2 rejected in 24 hours').waitFor();
        const search = page.getByRole('searchbox', {name:'Search rules'});
        await search.fill('no match');
        await page.getByText('Showing 0 of 1 rules').waitFor();
        await page.getByRole('button', {name:'Clear search'}).click();
        await page.getByText('Showing 1 of 1 rules').waitFor();
        await page.getByRole('button', {name:'New rule'}).click();
        await page.locator('#rule-id').fill('qa-new');
        await page.locator('#rule-name').fill('QA new rule');
        await page.getByRole('button', {name:'Review changes'}).click();
        const review = page.getByRole('dialog', {name:'Review the change'});
        await review.waitFor();
        const cancel = review.getByRole('button', {name:'Cancel'});
        assert.ok(await cancel.evaluate(el => el === document.activeElement));
        await page.keyboard.press('Shift+Tab');
        await page.keyboard.press('Shift+Tab');
        assert.ok(await review.evaluate(el => el.contains(document.activeElement)));
        await capture(page, 'rule-confirm-' + width);
        await page.keyboard.press('Escape');
        await review.waitFor({state:'hidden'});
        assert.equal(await page.locator('#rule-id').inputValue(), 'qa-new');
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('rules-create-edit-confirmation', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    const fixtureRules = [rule];
    const writes = [];
    try {
      await f.context.route(origin + '/api/proxy/api/rules**', async route => {
        const request = route.request();
        const url = new URL(request.url());
        const base = '/api/proxy/api/rules';
        if (request.method() === 'GET' && url.pathname === base) {
          return route.fulfill({json:fixtureRules});
        }
        if (request.method() === 'POST' && url.pathname === base) {
          const created = {...request.postDataJSON(), version:0};
          fixtureRules.push(created);
          writes.push('create');
          return route.fulfill({status:201, json:created});
        }
        if (request.method() === 'PUT' && url.pathname === base + '/new-fixture'
            && url.searchParams.get('ruleSetId') === 'qa-fixture'
            && request.headers()['if-match'] === '0') {
          const updated = {...fixtureRules[1], ...request.postDataJSON(), version:1};
          fixtureRules[1] = updated;
          writes.push('update');
          return route.fulfill({json:updated});
        }
        return route.fallback();
      });
      const page = await f.context.newPage();
      await page.goto(origin + '/rules', {waitUntil:'networkidle'});
      await page.getByRole('button', {name:'New rule'}).click();
      await page.locator('#rule-id').fill('new-fixture');
      await page.locator('#rule-name').fill('New fixture');
      await page.locator('#rule-set').fill('qa-fixture');
      await page.getByRole('button', {name:'Review changes'}).click();
      assert.deepEqual(writes, []);
      await page.getByRole('button', {name:'Reset counts and save'}).click();
      const row = page.getByRole('row').filter({hasText:'new-fixture'});
      await row.getByText('New fixture', {exact:true}).waitFor();
      await row.getByRole('button', {name:'Edit', exact:true}).click();
      await page.locator('#rule-name').fill('Updated fixture');
      await page.getByRole('button', {name:'Review changes'}).click();
      assert.deepEqual(writes, ['create']);
      await page.getByRole('button', {name:'Reset counts and save'}).click();
      await row.getByText('Updated fixture', {exact:true}).waitFor();
      assert.deepEqual(writes, ['create', 'update']);
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('rules-confirm-every-change', async () => {
    const texts = {
      en: {edit:'Edit', review:'Review changes', back:'Cancel', key:'Shared', remove:'Remove limit 1', fixed:'Fixed window', none:'none',
        menu:'Rule list Panel menu', csv:'Download CSV', file:'100 per 1 h (hourly, Token bucket)', add:'New rule', set:['Rule set', 'none', 'default'], discard:'Cancel',
        name:[['30 per 1 min · Name', 'none', 'burst']],
        many:[['Name', 'Limits', 'Login'], ['Limit per 1 min', '30', '1,200 (×40)'], ['Limit per 1 min · Algorithm', 'Token bucket', 'Fixed window'], ['Limit per 1 min · Name', 'none', 'burst'], ['Limit per 10 min', 'none', '100 (Token bucket)'], ['Limit per 1 h', '100 (hourly, Token bucket)', 'none']],
        log:['Limits', '30 per 1 min (Token bucket)', '30 per 1 min (burst, Token bucket)']},
      ko: {edit:'수정', review:'변경 내용 확인', back:'취소', key:'공용', remove:'1번 한도 삭제', fixed:'고정 윈도우', none:'없음',
        menu:'규칙 목록 패널 메뉴', csv:'CSV 내려받기', file:'1시간 100회 (hourly, 토큰 버킷)', add:'새 규칙', set:['규칙 묶음', '없음', 'default'], discard:'취소',
        name:[['1분 30회 · 이름', '없음', 'burst']],
        many:[['이름', 'Limits', 'Login'], ['1분 한도', '30회', '1,200회 (40배)'], ['1분 한도 · 알고리즘', '토큰 버킷', '고정 윈도우'], ['1분 한도 · 이름', '없음', 'burst'], ['10분 한도', '없음', '100회 (토큰 버킷)'], ['1시간 한도', '100회 (hourly, 토큰 버킷)', '없음']],
        log:['한도', '1분 30회 (토큰 버킷)', '1분 30회 (burst, 토큰 버킷)']},
    };
    const minute = {windowSeconds:60, capacity:30, label:'', algorithm:'TOKEN_BUCKET'};
    const hour = {windowSeconds:3600, capacity:100, label:'hourly', algorithm:'TOKEN_BUCKET'};
    const stored = {...rule, name:'Limits', scope:'GLOBAL', keyStrategyId:'global', bands:[hour, minute]};
    const entry = {id:'synthetic-entry', at:'2026-12-30T00:00:00Z', action:'RULE_UPDATE', actor:{subject:null, username:'qa-fixture', name:'SYNTHETIC QA'}, detail:null, target:{ruleSetId:'qa-fixture', ruleId:'qa-rule'}, before:{bands:[minute]}, after:{bands:[{...minute, label:'burst'}]}};
    for (const [locale, width, theme] of [['en', 1280, 'dark'], ['ko', 390, 'light']]) {
      const text = texts[locale];
      const f = await contextFor(width, locale, theme);
      try {
        await f.context.route(origin + '/api/proxy/api/rules**', route => route.request().method() === 'GET' ? route.fulfill({json:[stored]}) : route.fallback());
        await f.context.route(origin + '/api/proxy/api/audit?**', route => route.fulfill({json:{...emptyPage, content:[entry], totalElements:1}}));
        await f.context.route(origin + '/api/proxy/api/audit/synthetic-entry', route => route.fulfill({json:entry}));
        const page = await f.context.newPage();
        await page.goto(origin + '/rules', {waitUntil:'networkidle'});
        const dialog = page.getByRole('dialog').last();
        const rows = async () => {
          const cells = await dialog.locator('tbody tr').evaluateAll(all => all.map(row => [...row.cells].map(cell => cell.innerText.trim())));
          return cells.map(([field, before, , after]) => [field, before, after]);
        };
        // The Admin API puts a rule without a rule set into the one with the name default.
        await page.getByRole('button', {name:text.add, exact:true}).click();
        await page.locator('#rule-id').fill('loose');
        await page.locator('#rule-name').fill('Loose');
        await page.getByRole('button', {name:text.review}).click();
        await dialog.locator('tbody').waitFor();
        assert.deepEqual((await rows()).find(([field]) => field === text.set[0]), text.set);
        await dialog.getByRole('button', {name:text.back}).click();
        page.once('dialog', question => question.accept());
        await page.getByRole('dialog').getByRole('button', {name:text.discard, exact:true}).click();
        await page.locator('#rule-id').waitFor({state:'hidden'});

        await page.getByRole('button', {name:text.menu, exact:true}).click();
        const saved = page.waitForEvent('download');
        await page.getByRole('menuitem', {name:text.csv}).click();
        const file = await readFile(await (await saved).path(), 'utf8');
        assert.ok(file.includes(text.file), file);

        await page.getByRole('button', {name:text.edit, exact:true}).click();
        assert.equal((await page.locator('#rule-key-strategy').innerText()).trim(), text.key);
        assert.equal(await page.locator('#rule-set').count(), 0);
        await page.locator('#band-label-1').fill('burst');
        await page.getByRole('button', {name:text.review}).click();
        await dialog.locator('tbody').waitFor();
        assert.deepEqual(await rows(), text.name);
        await dialog.getByRole('button', {name:text.back}).click();

        await page.locator('#rule-name').fill('Login');
        await page.locator('#band-capacity-1').fill('1200');
        await page.locator('#band-algorithm-1').click();
        await page.getByRole('option', {name:text.fixed}).click();
        await page.getByRole('button', {name:text.remove}).click();
        await page.locator('#band-add').click();
        await page.getByRole('button', {name:text.review}).click();
        await dialog.locator('tbody').waitFor();
        assert.deepEqual(await rows(), text.many);
        await capture(page, 'rules-confirm-every-change-' + locale + '-' + width);
        await dialog.getByRole('button', {name:text.back}).click();
        await page.locator('#rule-name').fill('가'.repeat(200));
        await page.getByRole('button', {name:text.review}).click();
        await dialog.locator('tbody').waitFor();
        assert.ok(await dialog.locator('table').evaluate(table => table.offsetWidth <= table.parentElement.clientWidth), 'a long name makes the table wider than the dialog');

        await page.goto(origin + '/audit', {waitUntil:'networkidle'});
        await page.locator('button[aria-controls="audit-detail-synthetic-entry"]').click();
        const logged = await page.locator('#audit-detail-synthetic-entry tbody tr').evaluate(row => [...row.cells].map(cell => cell.innerText.trim()));
        assert.deepEqual([logged[0], logged[1], logged[3]], text.log);
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('rules-switch-delete-import-confirmation', async () => {
    for (const [locale, text] of Object.entries({
      en: {on:'Turn qa-rule on or off', off:'Turn rule off', first:'Someone else changed this rule first', remove:'Delete', confirmRemove:'Delete rule', cancel:'Cancel', set:/counts in progress of (this|the) rule set are reset|resets the counts in progress of the rule set/, all:/counts in progress of every rule set are reset/, imported:/^Imported 1 rules/},
      ko: {on:'qa-rule 사용 여부 바꾸기', off:'규칙 끄기', first:'다른 사람이 먼저 바꿨습니다', remove:'삭제', confirmRemove:'규칙 삭제', cancel:'취소', set:/이 규칙 묶음에서 진행 중인 횟수가 초기화됩니다/, all:/모든 규칙 묶음에서 진행 중인 횟수가 초기화됩니다/, imported:/^규칙 1개를 가져왔습니다/},
    })) {
      const f = await contextFor(1280, locale, 'dark');
      let stored = [rule];
      const writes = [];
      try {
        await f.context.route(origin + '/api/proxy/api/rules**', async route => {
          const request = route.request();
          const url = new URL(request.url());
          const base = '/api/proxy/api/rules';
          if (request.method() === 'GET' && url.pathname === base) return route.fulfill({json:stored});
          const scoped = url.searchParams.get('ruleSetId') === 'qa-fixture';
          if (request.method() === 'PATCH' && url.pathname === base + '/qa-rule/toggle' && scoped) {
            if (request.headers()['if-match'] !== String(stored[0].version)) return route.fulfill({status:409, json:{message:'changed'}});
            stored = [{...stored[0], enabled:!stored[0].enabled, version:stored[0].version + 1}];
            writes.push('switch');
            return route.fulfill({json:stored[0]});
          }
          if (request.method() === 'DELETE' && url.pathname === base + '/qa-rule' && scoped) {
            stored = [];
            writes.push('delete');
            return route.fulfill({status:204});
          }
          return route.fallback();
        });
        await f.context.route(origin + '/api/proxy/api/rules/import', async route => {
          stored = route.request().postDataJSON().rules;
          writes.push('import');
          return route.fulfill({json:{total:1, created:1, updated:0}});
        });
        const page = await f.context.newPage();
        await page.goto(origin + '/rules', {waitUntil:'networkidle'});
        const toggle = page.getByRole('switch', {name:text.on});
        const dialog = page.getByRole('dialog');

        // Nothing is written before the dialog is confirmed, and each dialog says what is reset.
        await toggle.click();
        await dialog.getByRole('note').getByText(text.set).waitFor();
        await dialog.getByRole('button', {name:text.cancel}).click();
        assert.deepEqual(writes, []);

        // Somebody else switches the rule off while the dialog is open. The click must not switch it on again.
        await toggle.click();
        stored = [{...stored[0], enabled:false, version:stored[0].version + 1}];
        await dialog.getByRole('button', {name:text.off, exact:true}).click();
        await page.getByText(text.first).waitFor();
        await page.getByRole('switch', {name:text.on, checked:false}).waitFor();
        assert.deepEqual(writes, []);

        stored = [{...stored[0], enabled:true, version:stored[0].version + 1}];
        await page.reload({waitUntil:'networkidle'});
        await toggle.click();
        await dialog.getByRole('button', {name:text.off, exact:true}).click();
        await page.getByRole('switch', {name:text.on, checked:false}).waitFor();
        assert.deepEqual(writes, ['switch']);

        await page.getByRole('button', {name:text.remove, exact:true}).click();
        await dialog.getByRole('note').getByText(text.set).waitFor();
        assert.deepEqual(writes, ['switch']);
        await dialog.getByRole('button', {name:text.confirmRemove, exact:true}).click();
        await toggle.waitFor({state:'hidden'});
        assert.deepEqual(writes, ['switch', 'delete']);

        const questions = [];
        let accept = false;
        page.on('dialog', question => {
          questions.push(question.message());
          return accept ? question.accept() : question.dismiss();
        });
        const file = {name:'rules.json', mimeType:'application/json', buffer:Buffer.from(JSON.stringify([rule]))};
        await page.locator('input[type="file"]').setInputFiles(file);
        while (questions.length < 1) await delay(20);
        assert.match(questions[0], text.all);
        assert.deepEqual(writes, ['switch', 'delete']);
        accept = true;
        await page.locator('input[type="file"]').setInputFiles(file);
        await page.getByText(text.imported).waitFor();
        await toggle.waitFor();
        assert.deepEqual(writes, ['switch', 'delete', 'import']);
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('rules-warn-about-policy-and-deny-list', async () => {
    const texts = {
      en: {on:'Turn per-user on or off', off:'Turn rule off', edit:'Edit', review:'Review changes', cancel:'Cancel', loading:/^Checking whether/, unknown:/could not find out/, denied:/holds 3 keys/, published:/has a published policy/, step:/grows or shrinks by a factor of 5 or more/, reset:/counts in progress of this rule set are reset|resets the counts in progress in every service/},
      ko: {on:'per-user 사용 여부 바꾸기', off:'규칙 끄기', edit:'수정', review:'변경 내용 확인', cancel:'취소', loading:/있는지 확인하는 중/, unknown:/확인하지 못했습니다/, denied:/키가 3개 있습니다/, published:/게시된 정책이 있습니다/, step:/5배 이상으로 늘거나 5분의 1 이하로/, reset:/진행 중인 횟수가 (모두 )?초기화됩니다/},
    };
    const stored = [{...rule, id:'per-ip'}, {...rule, id:'per-user', scope:'PER_USER', keyStrategyId:'userId'}];
    for (const [locale, width] of [['en', 1280], ['ko', 390]]) {
      const text = texts[locale];
      const f = await contextFor(width, locale, 'light');
      let answer;
      let status = new Promise(resolve => { answer = resolve; });
      try {
        await f.context.route(origin + '/api/proxy/api/rules', route => route.fulfill({json:stored}));
        await f.context.route(origin + '/api/proxy/api/rule-set-status?**', async route => route.fulfill(await status));
        const page = await f.context.newPage();
        await page.goto(origin + '/rules', {waitUntil:'networkidle'});
        const dialog = page.getByRole('dialog').last();
        const note = dialog.getByRole('note');

        await page.getByRole('switch', {name:text.on}).click();
        await note.getByText(text.loading).waitFor();
        const confirm = dialog.getByRole('button', {name:text.off, exact:true});
        assert.ok(await confirm.isDisabled(), 'More can still come');
        answer({json:{published:true, deniedKeys:3}});
        for (const warning of [text.denied, text.published, text.reset]) await note.getByText(warning).waitFor();
        assert.ok(await confirm.isEnabled());
        await capture(page, 'rules-policy-and-deny-list-' + locale + '-' + width);
        await dialog.getByRole('button', {name:text.cancel, exact:true}).click();

        // The dialog opens again after a while, and does not count on the answer it had.
        status = new Promise(resolve => { answer = resolve; });
        await delay(2100);
        await page.getByRole('switch', {name:text.on}).click();
        await note.getByText(text.loading).waitFor();
        assert.ok(await confirm.isDisabled(), 'The rule set can have changed');
        await confirm.focus();
        await page.keyboard.press('Enter');
        answer({json:{published:true, deniedKeys:0}});
        await note.getByText(text.loading).waitFor({state:'hidden'});
        await note.getByText(text.published).waitFor();
        assert.equal(await note.getByText(text.denied).count(), 0);
        assert.ok(await confirm.isEnabled());
        assert.ok(await confirm.evaluate(button => button === document.activeElement), 'The button keeps the focus while it waits');
        await dialog.getByRole('button', {name:text.cancel, exact:true}).click();

        status = {status:404, json:{message:'Not found'}};
        await page.reload({waitUntil:'networkidle'});
        await page.getByRole('row').filter({hasText:'per-user'}).getByRole('button', {name:text.edit, exact:true}).click();
        await page.locator('#band-capacity-0').fill('150');
        await page.getByRole('button', {name:text.review, exact:true}).click();
        for (const warning of [text.step, text.unknown, text.reset]) await note.getByText(warning).waitFor();
        assert.equal(await note.getByText(text.denied).count(), 0);
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('rules-refused-by-services', async () => {
    const texts = {
      en: {problem:/refuse every request of its rule set/, again:'Save again', same:/No value changes/, save:'Reset counts and save', conflict:/Someone else changed this rule first/},
      ko: {problem:/이 규칙 묶음의 요청을 모두 거부합니다/, again:'다시 저장', same:/바뀌는 값이 없습니다/, save:'횟수 초기화하고 저장', conflict:/다른 사람이 먼저 바꿨습니다/},
    };
    for (const [locale, width, theme, admin] of [['en', 1280, 'dark', true], ['ko', 390, 'light', true], ['ko', 1280, 'light', false]]) {
      const text = texts[locale];
      const f = await contextFor(width, locale, theme, admin);
      const bands = [{windowSeconds:60, capacity:10, label:''}, {windowSeconds:3600, capacity:100, label:''}];
      let stored = {...rule, id:'two-limits', bands, version:3, problems:['UNNAMED_LIMITS']};
      let answer = 409;
      let held = Promise.resolve();
      const writes = [];
      try {
        await f.context.route(origin + '/api/proxy/api/rules**', async route => {
          const request = route.request();
          if (request.method() === 'GET') return route.fulfill({json:[stored]});
          writes.push({method:request.method(), version:request.headers()['if-match'], bands:request.postDataJSON().bands});
          await held;
          if (answer !== 200) return route.fulfill({status:answer, json:{message:'Conflict'}});
          stored = {...stored, version:4, problems:undefined};
          return route.fulfill({json:stored});
        });
        const page = await f.context.newPage();
        await page.goto(origin + '/rules', {waitUntil:'networkidle'});
        const problem = page.getByRole('alert').filter({hasText:text.problem});
        await problem.getByText('qa-fixture / two-limits').waitFor();
        await capture(page, 'rules-refused-by-services-' + locale + '-' + width);
        const again = problem.getByRole('button', {name:text.again});
        if (!admin) {
          assert.equal(await again.count(), 0);
          continue;
        }
        const dialog = page.getByRole('dialog');
        await again.click();
        await dialog.getByText(text.same).waitFor();
        assert.deepEqual(writes, []);
        // A refusal has to show although no form is open.
        await dialog.getByRole('button', {name:text.save}).click();
        await page.getByRole('alert').filter({hasText:text.conflict}).waitFor();
        answer = 200;
        let release;
        held = new Promise(resolve => {release = resolve;});
        await again.click();
        await dialog.getByRole('button', {name:text.save}).click();
        // The dialog stays while the request runs, because the change can no longer be stopped.
        while (writes.length < 2) await delay(20);
        await page.keyboard.press('Escape');
        assert.ok(await dialog.isVisible());
        release();
        await dialog.waitFor({state:'hidden'});
        await problem.waitFor({state:'hidden'});
        assert.equal(writes.length, 2);
        assert.equal(writes[1].method, 'PUT');
        assert.equal(writes[1].version, '3');
        assert.deepEqual(writes[1].bands.map(band => [band.windowSeconds, band.capacity, band.label]), [[60, 10, ''], [3600, 100, '']]);
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('rules-too-large-for-redis', async () => {
    const texts = {
      en: {add:'New rule', review:'Review changes', save:'Reset counts and save', advice:/a token bucket holds at most 104,249 requests per 24 h\. Choose the sliding or fixed window/, refused:/Nothing was saved\. qa-fixture \/ big-day: /, close:'Cancel', toggle:'Turn big-day on or off', on:'Turn rule on', stops:/cannot count this rule/, edit:'Edit', algorithm:'Algorithm', fixed:'Fixed window'},
      ko: {add:'새 규칙', review:'변경 내용 확인', save:'횟수 초기화하고 저장', advice:/토큰 버킷은 24시간에 최대 104,249회까지 됩니다\. 더 큰 한도에는 슬라이딩 윈도우나 고정 윈도우를/, refused:/저장하지 않았습니다\. qa-fixture \/ big-day: /, close:'취소', toggle:'big-day 사용 여부 바꾸기', on:'규칙 켜기', stops:/한도를 세지 못해/, edit:'수정', algorithm:'알고리즘', fixed:'고정 윈도우'},
    };
    for (const [locale, width, theme] of [['en', 1280, 'dark'], ['ko', 390, 'light']]) {
      const text = texts[locale];
      const f = await contextFor(width, locale, theme);
      const big = {...rule, id:'big-day', bands:[{windowSeconds:86400, capacity:200000, label:'', algorithm:'TOKEN_BUCKET'}], enabled:false};
      let stored = [];
      const written = [];
      const refusal = {status:400, json:{status:400, code:'TOKEN_BUCKET_TOO_LARGE', message:'SERVER TEXT', details:['bands[0].capacity: SERVER TEXT']}};
      try {
        await f.context.route(origin + '/api/proxy/api/rules**', async route => {
          const request = route.request();
          if (request.method() === 'GET') return route.fulfill({json:stored});
          const body = request.method() === 'PATCH' ? big : request.postDataJSON();
          if (body.bands[0].algorithm === 'TOKEN_BUCKET') return route.fulfill(refusal);
          written.push(body.bands[0].algorithm);
          stored = [{...big, ...body, version:1}];
          return route.fulfill({status:request.method() === 'POST' ? 201 : 200, json:stored[0]});
        });
        await f.context.route(origin + '/api/proxy/api/rules/import', route => route.fulfill({...refusal, json:{...refusal.json, details:['rules[2].bands[0].capacity: SERVER TEXT']}}));
        const page = await f.context.newPage();
        await page.goto(origin + '/rules', {waitUntil:'networkidle'});
        const dialog = page.getByRole('dialog').last();

        // The form warns while the limit is typed, and explains the refusal in its own words.
        await page.getByRole('button', {name:text.add}).click();
        await page.locator('#rule-id').fill('big-day');
        await page.locator('#rule-name').fill('Big day');
        await page.locator('#rule-set').fill('qa-fixture');
        await page.locator('#band-window-0').fill('86400');
        await page.locator('#band-capacity-0').fill('104249');
        assert.equal(await page.getByText(text.advice).count(), 0);
        await page.locator('#band-capacity-0').fill('200000');
        await page.getByRole('status').filter({hasText:text.advice}).waitFor();
        await page.getByRole('button', {name:text.review}).click();
        await dialog.getByRole('button', {name:text.save}).click();
        await page.getByRole('alert').filter({hasText:text.refused}).filter({hasText:text.advice}).waitFor();
        assert.equal(await page.locator('#band-capacity-0').getAttribute('aria-invalid'), 'true');
        assert.equal(await page.getByText('SERVER TEXT').count(), 0);
        await capture(page, 'rules-too-large-form-' + locale + '-' + width);
        // Once corrected, the refusal does not come back with the way out of the review.
        await page.locator('#band-capacity-0').fill('104249');
        await page.getByRole('button', {name:text.review}).click();
        await dialog.getByRole('button', {name:text.close, exact:true}).click();
        assert.equal(await page.getByText(text.refused).count(), 0);
        assert.equal(await page.locator('#band-capacity-0').getAttribute('aria-invalid'), 'false');
        await page.locator('#band-capacity-0').fill('200000');
        await page.locator('#band-algorithm-0').click();
        await page.getByRole('option', {name:text.fixed}).click();
        assert.equal(await page.getByRole('status').filter({hasText:text.advice}).count(), 0);
        assert.equal(await page.locator('#band-capacity-0').getAttribute('aria-invalid'), 'false');
        await page.getByRole('button', {name:text.review}).click();
        await dialog.getByRole('button', {name:text.save}).click();
        await page.locator('#rule-id').waitFor({state:'hidden'});
        assert.deepEqual(written, ['FIXED_WINDOW']);

        // Switching on and importing are refused with the same words, without a form.
        stored = [...Array.from({length:30}, (_, index) => ({...rule, id:'a-rule-' + index})), big];
        await page.reload({waitUntil:'networkidle'});
        await page.getByRole('switch', {name:text.toggle}).click();
        await dialog.getByRole('button', {name:text.on, exact:true}).click();
        const refused = page.getByRole('alert').filter({hasText:text.refused}).filter({hasText:text.advice});
        await refused.waitFor();
        const seen = await refused.evaluate(element => {const {top, bottom} = element.getBoundingClientRect(); return top >= 0 && bottom <= innerHeight;});
        assert.ok(seen, 'the refusal stands outside of the window');
        await refused.getByRole('button').click();
        await refused.waitFor({state:'hidden'});
        page.on('dialog', question => question.accept());
        await page.locator('input[type="file"]').setInputFiles({name:'rules.json', mimeType:'application/json', buffer:Buffer.from(JSON.stringify([{...rule, id:'fits'}, {...big, id:'stays-off'}, {...big, enabled:true}]))});
        await refused.waitFor();

        // A stored rule that stops the services is named above the list and leads to the form.
        stored = [{...big, enabled:true, problems:['TOKEN_BUCKET_TOO_LARGE']}];
        await page.reload({waitUntil:'networkidle'});
        const problem = page.getByRole('alert').filter({hasText:text.stops}).filter({hasText:text.advice});
        await problem.getByText('qa-fixture / big-day').waitFor();
        await capture(page, 'rules-too-large-stored-' + locale + '-' + width);
        await problem.getByRole('button', {name:text.edit}).click();
        assert.equal(await page.locator('#band-capacity-0').inputValue(), '200000');
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  const minuteAndHour = [{windowSeconds:60, capacity:10, label:'', algorithm:'TOKEN_BUCKET'}, {windowSeconds:3600, capacity:100, label:'hourly', algorithm:'TOKEN_BUCKET'}];
  const perIp = {...rule, id:'login-per-ip', name:'Login per IP', onLimitExceedPolicy:'WAIT_FOR_REFILL', ruleSetId:'login-api', tags:['login', 'web'], attributes:{owner:'team-a', tier:2}, bands:minuteAndHour, version:3};
  const perUser = {...rule, id:'login-per-user', name:'Login per user', scope:'PER_USER', keyStrategyId:'userId', ruleSetId:'login-api', bands:[{windowSeconds:60, capacity:20, label:'', algorithm:'TOKEN_BUCKET'}]};
  const change = (...parts) => preparedAddress('change', [['rule', 'login-per-ip'], ['set', 'login-api'], ['version', '3'], ...parts]);
  const largerMinute = [['limit.60', '20.TOKEN_BUCKET'], ['was.limit.60', '10.TOKEN_BUCKET']];
  await scenario('prepared-change-review-and-save', async () => {
    const texts = {
      en: {title:'Review the change', origin:'This change came with the address. Nothing is saved yet.', row:['Limit per 1 min', '10', '20 (×2)'], same:'Unchanged: Per IP · 100 per 1 h · on', others:'Other enabled rules in this rule set: login-per-user (Per user) 20 per 1 min', traffic:'Last 24 hours, login-api: no recorded requests', published:/has a published policy/, reset:/resets the counts in progress/, cancel:'Cancel', edit:'Change the values', save:'Reset counts and save', conflict:/Someone else changed this rule first/, saved:'The change in this address was saved.', again:'The change in this address is already saved.', close:'Dismiss', review:'Review changes'},
      ko: {title:'변경 내용 확인', origin:'주소에 담긴 변경입니다. 아직 저장되지 않았습니다.', row:['1분 한도', '10회', '20회 (2배)'], same:'그대로인 것: IP별 · 1시간 100회 · 켜짐', others:'이 묶음에 켜져 있는 다른 규칙: login-per-user (사용자별) 1분 20회', traffic:'최근 24시간 login-api: 기록된 요청이 없습니다', published:/게시된 정책이 있습니다/, reset:/진행 중인 횟수가 모두 초기화됩니다/, cancel:'취소', edit:'값 고치기', save:'횟수 초기화하고 저장', conflict:/다른 사람이 먼저 바꿨습니다/, saved:'이 주소에 담긴 변경을 저장했습니다.', again:'이 주소에 담긴 변경은 이미 저장되어 있습니다.', close:'닫기', review:'변경 내용 확인'},
    };
    for (const [locale, width, theme] of [['en', 1280, 'dark'], ['ko', 390, 'light'], ['en', 360, 'light']]) {
      const text = texts[locale];
      const f = await contextFor(width, locale, theme);
      let stored = [perIp, perUser];
      let answer = 409;
      const writes = [];
      try {
        await f.context.route(origin + '/api/proxy/api/rule-set-status?**', route => route.fulfill({json:{published:true, deniedKeys:0}}));
        await f.context.route(origin + '/api/proxy/api/rules**', route => route.request().method() === 'GET' ? route.fulfill({json:stored}) : route.fallback());
        await f.context.route(origin + '/api/proxy/api/rules/login-per-ip?**', route => {
          const request = route.request();
          const sent = request.postDataJSON();
          writes.push([request.method(), new URL(request.url()).search, request.headers()['if-match'], sent]);
          if (answer !== 200) return route.fulfill({status:answer, json:{message:'Conflict'}});
          stored = [{...stored[0], ...sent, version:4}, perUser];
          return route.fulfill({json:stored[0]});
        });
        const page = await f.context.newPage();
        const dialog = page.getByRole('dialog', {name:text.title}).last();
        const save = dialog.getByRole('button', {name:text.save, exact:true});
        const waiting = async () => await save.getAttribute('aria-disabled') === 'true';
        const settled = () => readToTheEnd(dialog, text.save);

        await page.goto(change(...largerMinute), {waitUntil:'networkidle'});
        await dialog.getByText(text.origin, {exact:true}).waitFor();
        const cells = await dialog.locator('tbody tr').evaluateAll(all => all.map(row => [...row.cells].map(cell => cell.innerText.trim())));
        assert.deepEqual(cells.map(([field, before, , after]) => [field, before, after]), [text.row]);
        for (const fact of [text.same, text.others, text.traffic]) await dialog.getByRole('listitem').getByText(fact, {exact:true}).waitFor();
        for (const warning of [text.published, text.reset]) await dialog.getByRole('note').getByText(warning).waitFor();
        await settled();
        await capture(page, 'prepared-change-' + locale + '-' + width);

        // A click that was meant for another window is no yes, and the way out saves nothing.
        const behind = await f.context.newPage();
        await behind.addInitScript(() => { document.hasFocus = () => false; });
        await behind.goto(change(...largerMinute), {waitUntil:'networkidle'});
        const unseen = behind.getByRole('dialog', {name:text.title}).getByRole('button', {name:text.save, exact:true});
        await unseen.scrollIntoViewIfNeeded();
        await behind.getByRole('note').evaluate(note => note.nextElementSibling.scrollIntoView({block:'nearest'}));
        await delay(1500);
        assert.equal(await unseen.getAttribute('aria-disabled'), 'true', 'Nobody has seen this tab yet');
        await behind.evaluate(() => window.dispatchEvent(new Event('focus')));
        await behind.getByRole('button', {name:text.save, exact:true, disabled:false}).waitFor();
        await behind.close();
        await page.bringToFront();
        assert.ok(await dialog.getByRole('button', {name:text.cancel, exact:true}).evaluate(button => button === document.activeElement));
        await page.evaluate(() => window.dispatchEvent(new Event('blur')));
        assert.ok(await waiting());
        await page.evaluate(() => window.dispatchEvent(new Event('focus')));
        assert.ok(await waiting());
        await save.evaluate(button => button.click());
        await settled();
        await page.keyboard.press('Escape');
        await dialog.waitFor({state:'hidden'});
        await page.waitForURL(origin + '/rules');
        assert.deepEqual(writes, []);

        // A refusal stays in the dialog. After the yes the same address only says that it is done.
        await page.goto(change(...largerMinute), {waitUntil:'networkidle'});
        await settled();
        await save.click();
        await dialog.getByRole('alert').getByText(text.conflict).waitFor();
        answer = 200;
        await save.click();
        await dialog.waitFor({state:'hidden'});
        const done = page.getByRole('status').filter({hasText:text.saved});
        await done.getByText('login-api / login-per-ip', {exact:true}).waitFor();
        // Everything that the address does not name goes back as it was read. Only the attributes are
        // left out, because JSON does not know every type that they can have.
        const {id, ...untouched} = {...perIp, attributes:{}};
        const sent = {...untouched, bands:[{...minuteAndHour[0], capacity:20}, minuteAndHour[1]]};
        const put = ['PUT', '?ruleSetId=login-api&prepared=true', '3'];
        assert.deepEqual(writes, [[...put, sent], [...put, sent]]);
        await page.reload({waitUntil:'networkidle'});
        const again = page.getByRole('status').filter({hasText:text.again});
        await again.waitFor();
        await capture(page, 'prepared-change-saved-' + locale + '-' + width);
        await again.getByRole('button', {name:text.close, exact:true}).click();
        await page.waitForURL(origin + '/rules');

        // The form takes over the values of the address, and the log still learns where they came from.
        stored = [perIp, perUser];
        await page.goto(change(['name', 'Login, larger'], ['was.name', 'Login per IP'], ...largerMinute), {waitUntil:'networkidle'});
        await dialog.getByRole('button', {name:text.edit, exact:true}).click();
        assert.equal(await page.locator('#rule-name').inputValue(), 'Login, larger');
        assert.equal(await page.locator('#band-capacity-0').inputValue(), '20');
        await page.locator('#band-capacity-0').fill('15');
        await page.getByRole('button', {name:text.review, exact:true}).click();
        await dialog.getByRole('note').getByText(text.published).waitFor();
        await dialog.getByRole('button', {name:text.save, exact:true}).click();
        await page.waitForURL(origin + '/rules');
        assert.deepEqual(writes[2], [...put, {...sent, name:'Login, larger', bands:[{...minuteAndHour[0], capacity:15}, minuteAndHour[1]]}]);

        // An address can switch a rule off as well.
        stored = [perIp, perUser];
        await page.goto(change(['state', 'off'], ['was.state', 'on']), {waitUntil:'networkidle'});
        await settled();
        await save.click();
        await done.waitFor();
        assert.deepEqual(writes[3], [...put, {...untouched, enabled:false}]);
        assert.equal(writes.length, 4);
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('prepared-new-rule', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    const created = [];
    try {
      await f.context.route(origin + '/api/proxy/api/rules**', route => route.request().method() === 'GET' ? route.fulfill({json:[perIp, ...created.map(([, body]) => body)]}) : route.fallback());
      await f.context.route(origin + '/api/proxy/api/rules?prepared=true', route => {
        created.push([route.request().method(), {...route.request().postDataJSON(), version:0}]);
        return route.fulfill({status:201, json:created[0][1]});
      });
      const page = await f.context.newPage();
      await page.goto(preparedAddress('new', [['rule', 'pay-per-ip'], ['set', 'pay-api'], ['name', 'Pay & go 100%'], ['scope', 'PER_IP'], ['state', 'on'], ['limit.60', '10.TOKEN_BUCKET'], ['limit.2592000', '1000000.FIXED_WINDOW']]), {waitUntil:'networkidle'});
      const dialog = page.getByRole('dialog', {name:'Review the change'});
      await dialog.getByText('New rule pay-api / pay-per-ip', {exact:true}).waitFor();
      const cells = await dialog.locator('tbody tr').evaluateAll(all => all.map(row => [row.cells[0].innerText.trim(), row.cells[3].innerText.trim()]));
      assert.deepEqual(cells, [['Name', 'Pay & go 100%'], ['Status', 'on'], ['Target', 'Per IP'], ['Key', 'Client IP'], ['When exceeded', 'Reject (429)'], ['Limit per 1 min', '10 (Token bucket)'], ['Limit per 30 days', '1,000,000 (Fixed window)'], ['Rule set', 'pay-api']]);
      for (const warning of [/The rule set pay-api has no rule yet/, /applies to every request/]) await dialog.getByRole('note').getByText(warning).waitFor();
      await readToTheEnd(dialog, 'Reset counts and save');
      await capture(page, 'prepared-new-rule-1280');
      await dialog.getByRole('button', {name:'Reset counts and save', exact:true}).click();
      await page.getByRole('status').filter({hasText:'The change in this address was saved.'}).waitFor();
      await page.getByRole('row').filter({hasText:'pay-per-ip'}).waitFor();
      assert.equal(created.length, 1);
      assert.deepEqual(created[0], ['POST', {id:'pay-per-ip', name:'Pay & go 100%', enabled:true, scope:'PER_IP', keyStrategyId:'ip', onLimitExceedPolicy:'REJECT_REQUEST', bands:[{windowSeconds:60, capacity:10, label:'', algorithm:'TOKEN_BUCKET'}, {windowSeconds:2592000, capacity:1000000, label:'', algorithm:'FIXED_WINDOW'}], ruleSetId:'pay-api', tags:[], attributes:{}, version:0}]);
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('prepared-change-that-cannot-be-saved', async () => {
    const addresses = {
      'has another version':[preparedAddress('change', [['rule', 'login-per-ip'], ['set', 'login-api'], ['version', '2'], ...largerMinute]), /The rule changed after this address was made/],
      'names no rule':[preparedAddress('change', [['rule', 'gone'], ['set', 'login-api'], ['version', '3'], ...largerMinute]), /does not exist/],
      'lost its end':[change(...largerMinute).replace(/&check=.*/, ''), /cannot read the change in this address/],
      'takes an id again':[preparedAddress('new', [['rule', 'login-per-ip'], ['set', 'login-api'], ['name', 'Again'], ['scope', 'PER_IP'], ['state', 'on'], ['limit.60', '5.TOKEN_BUCKET']]), /already has a rule with this ID/],
    };
    const f = await contextFor(1280, 'en', 'dark');
    const viewer = await contextFor(390, 'en', 'light', false);
    try {
      for (const one of [f, viewer]) await one.context.route(origin + '/api/proxy/api/rules', route => route.fulfill({json:[perIp, perUser]}));
      const page = await f.context.newPage();
      for (const [name, [address, reason]] of Object.entries(addresses)) {
        await page.goto(address, {waitUntil:'networkidle'});
        const hint = page.getByRole('status').filter({hasText:reason});
        await hint.waitFor();
        assert.match(await hint.innerText(), /Nothing was saved/, name);
        assert.equal(await page.getByRole('dialog').count(), 0, name);
        await page.getByText('Login per user', {exact:true}).waitFor();
      }
      await capture(page, 'prepared-change-refused-1280');

      // A viewer reads the change and hands the address on.
      await viewer.context.grantPermissions(['clipboard-read', 'clipboard-write'], {origin});
      const reader = await viewer.context.newPage();
      const named = change(['name', 'Login *per* IP'], ['was.name', 'Login per IP'], ...largerMinute);
      await reader.goto(named, {waitUntil:'networkidle'});
      const dialog = reader.getByRole('dialog', {name:'Review the change'});
      await dialog.getByText('Only an administrator can save it. Send the address of this page to one of them.').waitFor();
      assert.deepEqual(await dialog.locator('footer button').allInnerTexts(), ['Close', 'Copy the address']);
      await capture(reader, 'prepared-change-viewer-390');
      await dialog.getByRole('button', {name:'Copy the address', exact:true}).click();
      await dialog.getByRole('button', {name:'Copied', exact:true}).waitFor();
      const copied = await reader.evaluate(() => navigator.clipboard.readText());
      assert.doesNotMatch(copied, /[+*]/, 'A chat makes something else of these characters');
      assert.equal(copied.replaceAll('%20', '+').replaceAll('%2A', '*'), named);

      // Without the menu of the rules the page shows no part of the change.
      await viewer.context.route(origin + '/api/proxy/api/me', route => route.fulfill({json:{username:'qa-fixture', name:'SYNTHETIC QA', roles:['USER'], canWrite:false, menus:['overview']}}));
      await reader.goto(change(...largerMinute), {waitUntil:'networkidle'});
      await reader.getByText(/does not have the Rules menu/).waitFor();
      assert.equal(await reader.getByText('login-per-ip').count(), 0);
      assert.deepEqual([...f.unexpected, ...viewer.unexpected], []);
    } finally { await f.context.close(); await viewer.context.close(); }
  });
  await scenario('prepared-change-is-read-to-its-end', async () => {
    const texts = {
      en: {title:'Review the change', save:'Reset counts and save', more:'There is more below. You can save once you have seen all of it.', wait:'You can save one second after you have seen all of it.'},
      ko: {title:'변경 내용 확인', save:'횟수 초기화하고 저장', more:'아래에 내용이 더 있습니다. 끝까지 보면 저장할 수 있습니다.', wait:'내용을 끝까지 보고 1초가 지나면 저장할 수 있습니다.'},
    };
    const address = preparedAddress('new', [['rule', 'pay-per-ip'], ['set', 'pay-api'], ['name', 'Pay'], ['scope', 'PER_IP'], ['state', 'on'], ['limit.60', '10.TOKEN_BUCKET'], ['limit.3600', '100.TOKEN_BUCKET'], ['limit.2592000', '1000.FIXED_WINDOW']]);
    // The lines that are on the screen as a whole.
    const visible = dialog => dialog.getByRole('note').evaluate(note => {
      const area = note.parentElement.getBoundingClientRect();
      return [...note.parentElement.querySelectorAll('tbody tr, li, [role=note] p')].flatMap((line, index) => {
        const box = line.getBoundingClientRect();
        return box.top >= area.top - 1 && box.bottom <= area.bottom + 1 ? [index] : [];
      });
    });
    for (const [locale, width, height] of [['en', 390, 664], ['en', 360, 640], ['ko', 360, 640], ['en', 667, 375]]) {
      const text = texts[locale];
      const f = await contextFor(width, locale, 'light');
      try {
        const page = await f.context.newPage();
        await page.setViewportSize({width, height});
        await page.goto(address, {waitUntil:'networkidle'});
        const dialog = page.getByRole('dialog', {name:text.title});
        const save = dialog.getByRole('button', {name:text.save, exact:true});
        const more = dialog.getByRole('button', {name:text.more, exact:true});
        await more.waitFor();
        await delay(1500);
        assert.equal(await save.getAttribute('aria-disabled'), 'true', 'The warnings were not on the screen yet');
        assert.equal(await save.evaluate(button => document.getElementById(button.getAttribute('aria-describedby')).textContent), text.wait);
        for (const button of await dialog.locator('footer button').all()) {
          const box = await button.boundingBox();
          assert.ok(box.x >= 0 && box.x + box.width <= width && box.y + box.height <= height, locale + ' ' + width + ' ' + await button.innerText() + ' ' + JSON.stringify(box));
        }
        await page.screenshot({path:output + '/prepared-change-more-below-' + locale + '-' + width + '.png'});
        const seen = new Set(await visible(dialog));
        await more.focus();
        for (let presses = 0; presses < 9 && await more.count() > 0; presses++) {
          await page.keyboard.press('Enter');
          await delay(200);
          (await visible(dialog)).forEach(line => seen.add(line));
        }
        await dialog.getByRole('button', {name:text.save, exact:true, disabled:false}).waitFor();
        assert.equal(await more.count(), 0);
        assert.equal(seen.size, await dialog.locator('tbody tr, li, [role=note] p').count(), 'No line is skipped on the way to the end');
        assert.ok(await dialog.getByRole('note').evaluate(note => note === document.activeElement), 'The focus stays in the dialog');
        await page.screenshot({path:output + '/prepared-change-end-' + locale + '-' + width + '.png'});
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('prepared-change-knows-the-policy-first', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    let answers;
    try {
      await f.context.route(origin + '/api/proxy/api/rules', route => route.fulfill({json:[perIp, perUser]}));
      await f.context.route(origin + '/api/proxy/api/rule-set-status?**', async route => route.fulfill(await answers.shift()));
      const page = await f.context.newPage();
      const dialog = page.getByRole('dialog', {name:'Review the change'});
      const note = dialog.getByRole('note');
      let answer;
      answers = [new Promise(resolve => { answer = resolve; })];
      await page.goto(change(...largerMinute));
      await note.getByText(/^Checking whether this rule set has a published policy/).waitFor();
      await delay(1500);
      assert.equal(await dialog.getByRole('button', {name:'Reset counts and save', exact:true}).getAttribute('aria-disabled'), 'true');
      answer({json:{published:true, deniedKeys:0}});
      await note.getByText(/get the change only when somebody puts it into the policy/).waitFor();
      assert.equal(await note.getByText(/^Checking whether/).count(), 0);
      await readToTheEnd(dialog, 'Reset counts and save');

      // The Admin API of an older Studio does not know the question.
      answers = [{status:404, json:{message:'Not found'}}];
      await page.goto(change(...largerMinute));
      await note.getByText(/could not find out whether this rule set has a published policy/).waitFor();
      await readToTheEnd(dialog, 'Reset counts and save');

      // An answer that never comes does not hold up the administrator for long.
      answers = [new Promise(() => {})];
      await page.goto(change(...largerMinute));
      await note.getByText(/^Checking whether/).waitFor();
      await note.getByText(/could not find out whether this rule set has a published policy/).waitFor({timeout:8000});
      await readToTheEnd(dialog, 'Reset counts and save');
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('prepared-change-looks-again-before-saving', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    let stored;
    let policy;
    let reachable = true;
    let hold;
    let holdWrite;
    const writes = [];
    try {
      await f.context.route(origin + '/api/proxy/api/rule-set-status?**', route => route.fulfill({json:{published:policy, deniedKeys:0}}));
      await f.context.route(origin + '/api/proxy/api/rules', async route => {
        const now = stored;
        await hold;
        return reachable ? route.fulfill({json:now}) : route.abort('failed');
      });
      await f.context.route(origin + '/api/proxy/api/rules/login-per-ip?**', async route => {
        writes.push(route.request().postDataJSON().bands.map(band => band.capacity));
        await holdWrite;
        stored = [{...stored[0], ...route.request().postDataJSON(), version:stored[0].version + 1}, stored[1]];
        return route.fulfill({json:stored[0]});
      });
      const page = await f.context.newPage();
      const dialog = page.getByRole('dialog', {name:'Review the change'});
      const save = dialog.getByRole('button', {name:'Reset counts and save', exact:true});
      const open = async () => {
        stored = [perIp, perUser];
        policy = false;
        await page.goto(change(...largerMinute), {waitUntil:'networkidle'});
        await readToTheEnd(dialog, 'Reset counts and save');
      };
      const again = dialog.getByRole('alert').getByText(/Something below changed while this page was open/);
      const perHour = capacity => ({...perUser, bands:[{...perUser.bands[0], capacity}]});
      // Somebody comes back to this window after a while, and the list is loaded anew.
      const comeBackUntil = async ready => {
        for (let tries = 0; tries < 20 && !await ready(); tries++) {
          await page.evaluate(() => window.dispatchEvent(new Event('focus')));
          await delay(500);
        }
        assert.ok(await ready());
      };

      // Another rule of the set changes, and then somebody publishes a policy.
      await open();
      stored = [perIp, perHour(40)];
      await save.click();
      await again.waitFor();
      await dialog.getByText('Other enabled rules in this rule set: login-per-user (Per user) 40 per 1 min', {exact:true}).waitFor();
      assert.equal(await save.getAttribute('aria-disabled'), 'true', 'Nobody can have read the new lines yet');
      await readToTheEnd(dialog, 'Reset counts and save');
      policy = true;
      await save.click();
      await dialog.getByRole('note').getByText(/has a published policy/).waitFor();
      await again.waitFor();
      await capture(page, 'prepared-change-read-again-1280');
      await readToTheEnd(dialog, 'Reset counts and save');

      // Everything is as it was at first, which still is not what stood here at the click.
      stored = [perIp, perUser];
      policy = false;
      await save.click();
      await dialog.getByRole('note').getByText(/has a published policy/).waitFor({state:'hidden'});
      await again.waitFor();
      assert.equal(await save.getAttribute('aria-disabled'), 'true');
      await readToTheEnd(dialog, 'Reset counts and save');
      reachable = false;
      await save.click();
      const unreachable = dialog.getByRole('alert').getByText(/could not reach the server/);
      await unreachable.waitFor();
      assert.deepEqual(writes, []);

      // The older reason does not hide that something changed, and the click answers both.
      reachable = true;
      stored = [perIp, perHour(50)];
      const perUserLine = capacity => dialog.getByText('Other enabled rules in this rule set: login-per-user (Per user) ' + capacity + ' per 1 min', {exact:true});
      await comeBackUntil(async () => await perUserLine(50).count() > 0);
      await unreachable.waitFor();
      await again.waitFor();
      await readToTheEnd(dialog, 'Reset counts and save');
      let release;
      holdWrite = new Promise(resolve => { release = resolve; });
      const sent = page.waitForRequest(request => request.method() === 'PUT');
      await save.click();
      await sent;
      await delay(300);
      assert.equal(await dialog.getByRole('alert').count(), 0, 'Nothing changed since the click');
      release();
      holdWrite = undefined;
      await page.getByRole('status').filter({hasText:'The change in this address was saved.'}).waitFor();
      assert.deepEqual(writes, [[20, 100]]);

      // Every change of the lines counts, also a second one after somebody read about the first.
      await page.setViewportSize({width:667, height:375});
      await open();
      assert.equal(await again.count(), 0);
      for (const capacity of [40, 41]) {
        stored = [perIp, perHour(capacity)];
        await comeBackUntil(async () => await perUserLine(capacity).count() > 0);
        await again.waitFor();
        await delay(1500);
        assert.equal(await save.getAttribute('aria-disabled'), 'true', 'The end is out of sight again');
        assert.ok(await dialog.getByRole('alert').evaluate(alert => alert.getBoundingClientRect().top >= alert.parentElement.getBoundingClientRect().top), 'The notice is on the screen');
        await readToTheEnd(dialog, 'Reset counts and save');
      }
      // Why nothing was saved is something to read too.
      reachable = false;
      await save.click();
      await unreachable.waitFor();
      await delay(1500);
      assert.equal(await save.getAttribute('aria-disabled'), 'true');
      reachable = true;
      await page.setViewportSize({width:1280, height:900});

      // Nothing is sent while the rules are read again, so closing the dialog or leaving the page still ends it all.
      const clickAndWait = async () => {
        await open();
        hold = new Promise(resolve => { release = resolve; });
        await save.click();
        await page.waitForFunction(() => document.querySelector('[role=dialog] [data-autofocus] + button').getAttribute('aria-disabled') === 'true');
        hold = undefined;
      };
      await clickAndWait();
      await page.keyboard.press('Escape');
      await dialog.waitFor({state:'hidden'});
      await page.waitForURL(origin + '/rules');
      // The list goes on without that answer, and does not go back to it when it comes at last.
      stored = [perIp, {...perUser, name:'Renamed meanwhile'}];
      const renamed = page.getByText('Renamed meanwhile', {exact:true});
      await comeBackUntil(async () => await renamed.count() > 0);
      release();
      await delay(500);
      assert.equal(await renamed.count(), 1);
      await clickAndWait();
      await page.evaluate(() => window.next.router.push('/overview'));
      await dialog.waitFor({state:'hidden'});
      release();
      await delay(500);
      assert.equal(writes.length, 1);

      // A newer list can say so before the older answer comes, and then that answer saves nothing.
      const outdated = page.getByRole('status').filter({hasText:'The rule changed after this address was made.'});
      const changedByOthers = [{...perIp, bands:[{...minuteAndHour[0], capacity:12}, minuteAndHour[1]], version:4}, perUser];
      await clickAndWait();
      stored = changedByOthers;
      await comeBackUntil(async () => await outdated.count() > 0);
      release();
      await delay(500);
      assert.equal(await outdated.count(), 1);
      assert.equal(writes.length, 1);

      // An answer that never comes does not lock the button for ever. Here time runs ten times as fast.
      const quick = await f.context.newPage();
      await quick.addInitScript(() => {
        const timeout = AbortSignal.timeout;
        AbortSignal.timeout = millis => timeout.call(AbortSignal, millis / 10);
      });
      stored = [perIp, perUser];
      await quick.goto(change(...largerMinute), {waitUntil:'networkidle'});
      const waiting = quick.getByRole('dialog', {name:'Review the change'});
      await readToTheEnd(waiting, 'Reset counts and save');
      hold = new Promise(() => {});
      await waiting.getByRole('button', {name:'Reset counts and save', exact:true}).click();
      await waiting.getByRole('alert').getByText(/could not reach the server/).waitFor({timeout:8000});
      hold = undefined;
      await readToTheEnd(waiting, 'Reset counts and save');
      await quick.close();
      assert.equal(writes.length, 1);

      // The rule itself changes.
      await open();
      stored = changedByOthers;
      await save.click();
      await outdated.waitFor();
      assert.equal(await dialog.count(), 0);
      assert.equal(writes.length, 1);
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('prepared-change-slow-or-lost-answer', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    let stored;
    let answer;
    let listFails;
    let writes;
    try {
      await f.context.route(origin + '/api/proxy/api/rules', route => listFails && writes > 0 ? route.fulfill({status:503, json:{message:'Synthetic QA failure'}}) : route.fulfill({json:stored}));
      await f.context.route(origin + '/api/proxy/api/rules/login-per-ip?**', async route => {
        writes += 1;
        stored = [{...stored[0], ...route.request().postDataJSON(), version:4}, perUser];
        const json = stored[0];
        await answer(route, json);
      });
      const page = await f.context.newPage();
      // Somebody presses Escape in the very moment in which the change is sent.
      await page.addInitScript(() => {
        const send = window.fetch;
        window.fetch = (...request) => {
          const sent = send(...request);
          if (request[1]?.method === 'PUT') document.dispatchEvent(new KeyboardEvent('keydown', {key:'Escape', cancelable:true}));
          return sent;
        };
      });
      const dialog = page.getByRole('dialog', {name:'Review the change'});
      const save = dialog.getByRole('button', {name:'Reset counts and save', exact:true});
      const saved = page.getByRole('status').filter({hasText:'The change in this address was saved.'});
      const open = async () => {
        stored = [perIp, perUser];
        listFails = false;
        writes = 0;
        await page.goto(change(...largerMinute), {waitUntil:'networkidle'});
        await readToTheEnd(dialog, 'Reset counts and save');
      };

      // A request on its way cannot be taken back, and a second click sends no second one.
      let release;
      const slow = new Promise(resolve => { release = resolve; });
      answer = async (route, json) => { await slow; await route.fulfill({json}); };
      await open();
      const sent = page.waitForRequest(request => request.method() === 'PUT');
      await save.dblclick();
      await sent;
      await page.keyboard.press('Escape');
      await dialog.getByRole('button', {name:'Cancel', exact:true}).evaluate(button => button.click());
      await dialog.getByRole('button', {name:'Change the values', exact:true}).evaluate(button => button.click());
      await save.evaluate(button => button.click());
      await delay(300);
      assert.equal(await dialog.count(), 1);
      assert.equal(await page.locator('#rule-name').count(), 0);
      release();
      await saved.waitFor();
      assert.equal(await dialog.count(), 0);
      assert.equal(writes, 1);

      // Another form on the same page does not bring the question back.
      await page.getByRole('row').filter({hasText:'login-per-user'}).getByRole('button', {name:'Edit', exact:true}).click();
      await page.locator('#rule-name').waitFor();
      await page.getByRole('dialog').getByRole('button', {name:'Cancel', exact:true}).click();
      await page.locator('#rule-name').waitFor({state:'hidden'});
      await saved.waitFor();
      assert.equal(await dialog.count(), 0);

      // The rule is saved, but the list behind it cannot be loaded any more.
      answer = (route, json) => route.fulfill({json});
      await open();
      listFails = true;
      await save.click();
      await saved.waitFor();
      assert.equal(await page.getByText(/Nothing was saved/).count(), 0);

      // The answer gets lost after the server saved the rule. The list tells what became of it.
      answer = route => route.abort('failed');
      await open();
      await save.click();
      await page.getByRole('status').filter({hasText:'The change in this address is already saved.'}).waitFor();
      assert.equal(await dialog.count(), 0);
      assert.equal(writes, 1);
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('prepared-change-opened-by-another-site', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    const other = 'https://other.example.com/';
    try {
      await f.context.route(origin + '/api/proxy/api/rules', route => route.fulfill({json:[perIp, perUser]}));
      await f.context.route(other, route => route.fulfill({contentType:'text/html', body:'<button>Open</button>'}));
      const page = await f.context.newPage();
      await page.goto(other);
      await page.evaluate(address => {
        document.querySelector('button').onclick = () => { window.opened = window.open(address); };
      }, change(...largerMinute));
      const popup = page.waitForEvent('popup');
      await page.getByRole('button').click();
      const tab = await popup;
      await tab.getByRole('dialog', {name:'Review the change'}).waitFor();
      // Otherwise that site could show another change while somebody reads this one.
      assert.equal(await page.evaluate(() => window.opened.closed), true);
      assert.equal(await tab.evaluate(() => window.opener), null);
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('events-filters-pagination-recovery',async()=>{
    const f=await contextFor(1280,'en','dark');
    const page=await f.context.newPage();const errors=[];
    page.on('pageerror',e=>errors.push({url:page.url(),message:e.message}));
    try{
      const now = new Date('2026-11-19T00:14:56.789Z');
      await page.clock.setFixedTime(now);
      await page.goto(origin+'/events',{waitUntil:'networkidle'});
      await page.locator('#event-inspector').getByText('synthetic-first-page',{exact:true}).waitFor();
      await page.getByText(/^Page received/).waitFor();
      const first={...f.eventRequests.at(-1)};
      assert.equal(Number(first.to), now.getTime() + 1);
      assert.equal(Number(first.to) - Number(first.from), 3_600_000);
      assert.equal(await page.locator('#events-to').evaluate(el => new Date(el.value).getTime()), Number(first.to));
      assert.ok((await page.getByText('Applied interval', {exact:false}).first().locator('..').innerText()).includes(':56.790'));
      assert.equal(first.limit,'50');assert.ok(Number(first.to)-Number(first.from)<=86400000);
      assert.ok(!(await page.locator('body').innerText()).includes('DO-NOT-RENDER'));
      await page.getByRole('button',{name:'Next',exact:true}).click();
      await page.locator('#event-inspector').getByText('synthetic-second-page',{exact:true}).waitFor();
      const second=f.eventRequests.at(-1);assert.equal(second.cursor,'opaque+/=cursor');assert.equal(second.from,first.from);assert.equal(second.to,first.to);
      assert.ok(await page.getByRole('button',{name:'Next',exact:true}).isDisabled());
      await page.getByRole('button',{name:'Previous',exact:true}).click();
      await page.locator('#event-inspector').getByText('synthetic-first-page',{exact:true}).waitFor();
      await page.getByLabel('Result',{exact:true}).selectOption('ALLOW');
      await page.getByRole('button',{name:'Apply filters',exact:true}).click();
      await page.locator('#event-inspector').getByText('Allowed',{exact:true}).waitFor();
      assert.equal(f.eventRequests.at(-1).to, first.to);
      assert.equal(f.eventRequests.at(-1).outcome,'ALLOW');assert.equal(f.eventRequests.at(-1).cursor,undefined);
      await page.getByRole('button',{name:'Next',exact:true}).click();
      await page.locator('#event-inspector').getByText('synthetic-second-page',{exact:true}).waitFor();
      await page.getByLabel('From (local time)',{exact:true}).fill('2026-01-01T10:00');
      await page.getByLabel('To (local time)',{exact:true}).fill('2026-01-01T11:00');
      await page.getByRole('button',{name:'Apply filters',exact:true}).click();
      await page.locator('#event-inspector').getByText('synthetic-first-page',{exact:true}).waitFor();
      assert.equal(Number(f.eventRequests.at(-1).to)-Number(f.eventRequests.at(-1).from),3600000);
      assert.equal(f.eventRequests.at(-1).cursor,undefined);
      assert.ok(await page.getByRole('button',{name:'Previous',exact:true}).isDisabled());
      const applied = page.getByText(/^Applied interval/).locator('..');
      const appliedText = await applied.innerText();
      const count=f.eventRequests.length;
      await page.getByLabel('To (local time)',{exact:true}).fill('2026-01-03T11:00');
      await page.getByRole('button',{name:'Apply filters',exact:true}).click();
      await page.getByText('Choose a valid interval of up to 24 hours.',{exact:true}).waitFor();await delay(200);assert.equal(f.eventRequests.length,count);
      assert.equal(await applied.innerText(), appliedText);
      const refreshed = new Date(now.getTime() + 12_345);
      await page.clock.setFixedTime(refreshed);
      f.setMode('error');await page.getByRole('button',{name:'Refresh latest hour',exact:true}).click();
      await page.getByText('Could not load recorded events. Try again.',{exact:true}).waitFor();
      assert.equal(Number(f.eventRequests.at(-1).to), refreshed.getTime() + 1);
      await capture(page,'events-error');
      f.setMode('normal');await page.getByRole('button',{name:'Retry',exact:true}).click();
      await page.locator('#event-inspector').getByText('synthetic-first-page',{exact:true}).waitFor();
      f.setMode('empty');await page.getByRole('button',{name:'Refresh latest hour',exact:true}).click();
      await page.getByText('No recorded events in this interval.',{exact:true}).waitFor();
      assert.ok(await page.getByRole('button',{name:'Next',exact:true}).isDisabled());
      await capture(page,'events-empty');
      f.setMode('normal');await page.getByRole('button',{name:'Refresh latest hour',exact:true}).click();
      await page.locator('#event-inspector').getByText('synthetic-first-page',{exact:true}).waitFor();
      assert.deepEqual(f.unexpected,[]);assert.deepEqual(errors,[]);
    }finally{await f.context.close();}
  });
  await scenario('events-dst-fall-back', async () => {
    const f = await contextFor(390, 'en', 'light', true, 'America/New_York');
    try {
      const page = await f.context.newPage();
      await page.clock.setFixedTime(new Date('2026-11-01T06:30:00Z'));
      await page.goto(origin + '/events', {waitUntil:'networkidle'});
      await page.locator('#event-inspector').getByText('synthetic-first-page',{exact:true}).waitFor();
      const first = f.eventRequests.at(-1);
      assert.equal(first.from, String(Date.parse('2026-11-01T05:30:00.001Z')));
      assert.equal(first.to, String(Date.parse('2026-11-01T06:30:00.001Z')));
      const applied = page.getByText(/^Applied interval/).locator('..');
      assert.ok((await applied.innerText()).includes('01:30:00.001 UTC-04:00'));
      assert.ok((await applied.innerText()).includes('01:30:00.001 UTC-05:00'));
      await page.getByLabel('Result', {exact:true}).selectOption('ALLOW');
      await page.getByRole('button', {name:'Apply filters'}).click();
      await page.locator('#event-inspector').getByText('Allowed',{exact:true}).waitFor();
      assert.deepEqual(f.eventRequests.at(-1), {...first, outcome:'ALLOW'});
      const changed = page.waitForRequest(r => r.url().includes('/api/events?') &&
        new URL(r.url()).searchParams.get('from') === String(Date.parse('2026-11-01T04:45:00Z')));
      await page.locator('#events-from').fill('2026-11-01T00:45');
      await page.getByRole('button', {name:'Apply filters'}).click();
      const request = await changed;
      assert.equal(new URL(request.url()).searchParams.get('to'), first.to);
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('events-viewer-denied',async()=>{
    const f=await contextFor(390,'en','dark',false);const page=await f.context.newPage();const errors=[];
    page.on('pageerror',e=>errors.push({url:page.url(),message:e.message}));
    try{
      await page.goto(origin+'/events',{waitUntil:'networkidle'});
      await page.getByText('You do not have permission to view this page.',{exact:true}).waitFor();
      assert.equal(await page.locator('nav a[href="/events"]').count(),0);
      assert.equal(f.eventRequests.length,0);
      await capture(page,'events-viewer');assert.deepEqual(f.unexpected,[]);assert.deepEqual(errors,[]);
    }finally{await f.context.close();}
  });
  await scenario('login-returns-to-the-opened-page', async () => {
    const f = await contextFor(1280, 'en', 'dark');
    const opened = '/events?window=6h&outcome=REJECT';
    const sent = [];
    try {
      // Stands in for Keycloak and answers like a sign in that was given up.
      await f.context.route(/\/api\/auth\/signin\/keycloak/, route => {
        const next = new URLSearchParams(route.request().postData()).get('callbackUrl');
        sent.push(next);
        return route.fulfill({json:{url:origin + '/login?callbackUrl=' + encodeURIComponent(origin + next) + '&error=OAuthCallback'}});
      });
      const page = await f.context.newPage();
      const signIn = page.getByRole('button', {name:'Sign in with Keycloak'});
      const failed = page.getByText('Sign-in failed.', {exact:false});

      // The session ended on the server while the console was open.
      let answer = 200;
      await f.context.route(origin + '/api/proxy/api/me', route => answer === 200 ? route.fallback() : route.fulfill({status:answer, json:{message:'Sign in again'}}));
      await page.goto(origin + opened, {waitUntil:'networkidle'});
      answer = 401;
      await page.reload();
      await signIn.click();
      await failed.waitFor();
      assert.deepEqual(sent, [opened]);

      // There is no session at all. The second attempt follows the failed one.
      await f.context.clearCookies({name:'next-auth.session-token'});
      await page.goto(origin + opened);
      await page.waitForURL(origin + '/login?callbackUrl=' + encodeURIComponent(opened));
      await signIn.click();
      await failed.waitFor();
      await Promise.all([page.waitForResponse(/\/api\/auth\/signin\/keycloak/), signIn.click()]);
      assert.deepEqual(sent, [opened, opened, opened]);

      // A link cannot use the sign in to lead to another site.
      await page.goto(origin + '/login?callbackUrl=' + encodeURIComponent('https://evil.example/rules'));
      await signIn.click();
      await failed.waitFor();
      assert.equal(sent.at(-1), '/');
      assert.deepEqual(f.unexpected, []);
    } finally { await f.context.close(); }
  });
  await scenario('ai-apps-guide', async () => {
    const steps = {
      claude: ['claude mcp add --transport http --scope user --client-id fluxgate-mcp-client fluxgate ' + mcpAddress, 'claude mcp login fluxgate', 'claude mcp list'],
      codex: ['codex mcp add fluxgate --url ' + mcpAddress + ' --oauth-client-id fluxgate-mcp-client', 'codex mcp list'],
    };
    for (const width of [390, 1280]) {
      const phone = width === 390;
      const f = await contextFor(width, 'en', phone ? 'light' : 'dark', !phone);
      try {
        await f.context.grantPermissions(['clipboard-read', 'clipboard-write'], {origin});
        // A console on plain http cannot write to the clipboard this way. The page has to copy without it.
        if (phone) await f.context.addInitScript(() => { if (navigator.clipboard) navigator.clipboard.writeText = undefined; });
        const page = await f.context.newPage();
        const errors = [];
        page.on('pageerror', error => errors.push(error.message));
        await page.goto(origin + (phone ? '/rules' : '/overview') + '?refresh=off', {waitUntil:'networkidle'});
        const link = page.locator('nav a[href="/ai-apps"]');
        assert.equal(await link.isVisible(), !phone);
        if (phone) {
          await page.getByRole('button', {name:/^Account/}).click();
          const menu = await page.getByRole('menu').boundingBox();
          assert.ok(menu.x >= 0 && menu.x + menu.width <= width, 'the account menu leaves the window');
          await page.getByRole('menuitem', {name:'AI apps (MCP)', exact:true}).click();
        } else await link.click();
        await page.waitForURL(origin + '/ai-apps');
        assert.equal(await page.locator('#main h1').count(), 1);

        const connect = page.locator('[data-panel]').filter({has: page.getByRole('heading', {name:'Connect', exact:true})});
        for (const [app, name] of [['claude', 'Claude Code'], ['codex', 'Codex']]) {
          await page.getByRole('radio', {name, exact:true}).click();
          await connect.getByText(steps[app][0], {exact:true}).waitFor();
          assert.deepEqual(await connect.locator('code[id]').allTextContents(), steps[app]);
          assert.equal(await connect.getByRole('button', {name:'Copied', exact:true}).count(), 0);
          await connect.getByRole('button', {name:'Copy', exact:true}).first().click();
          await connect.getByRole('button', {name:'Copied', exact:true}).waitFor();
          assert.equal(await page.evaluate(() => navigator.clipboard.readText()), steps[app][0]);
          await capture(page, 'ai-apps-' + app + '-' + width);
        }
        await page.getByRole('radio', {name:'Other', exact:true}).click();
        for (const value of [mcpAddress, 'fluxgate-mcp-client', 'studio.read']) await connect.getByText(value, {exact:true}).waitFor();
        await capture(page, 'ai-apps-other-' + width);
        assert.deepEqual(errors, []);
        assert.deepEqual(f.unexpected, []);
      } finally { await f.context.close(); }
    }
  });
  await scenario('viewer-navigation',async()=>{
    const f=await contextFor(390,'en','dark',false);
    try{const page=await f.context.newPage();await page.goto(origin+'/overview?refresh=off',{waitUntil:'networkidle'});assert.equal(await page.locator('nav a[href="/keys"]').count(),0);assert.equal(await page.locator('nav a[href="/audit"]').count(),0);await capture(page,'viewer-mobile');assert.deepEqual(f.unexpected,[]);}finally{await f.context.close();}
  });
})().catch(e=>failures.push({name:'harness',error:e.stack})).finally(async()=>{
  if(browser)await browser.close();if(server)server.kill('SIGTERM');
  await writeFile(output+'/report.json',JSON.stringify({synthetic:true,playwright:playwrightVersion,results,failures,browserDiagnostics,privateEndpointChecks,limitations:['No real backend, auth provider or production data','No manual visual judgement or WCAG certification','Rule create/edit writes use an in-memory browser fixture']},null,2));
  console.log('Captured',results.length,'views; failures:',failures.length);process.exitCode=failures.length?1:0;
});

