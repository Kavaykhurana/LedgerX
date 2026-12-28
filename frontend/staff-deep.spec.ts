import {test, expect} from '@playwright/test';
import {randomUUID} from 'node:crypto';
import {execFileSync} from 'node:child_process';

for (const role of ['ADMIN', 'COMPLIANCE']) test(`${role} staff screens, fallback and access boundaries`, async ({page, request}) => {
  test.skip(!/^https?:\/\/(localhost|127\.0\.0\.1)(:|\/|$)/.test(test.info().project.use.baseURL || ''), 'Local compose role promotion only');
  const email = `staff-${randomUUID()}@example.invalid`, password = randomUUID();
  const registered = await request.post('/api/auth/register', {data:{email,password}});
  expect(registered.status()).toBe(200);
  execFileSync('docker', ['compose','exec','-T','postgres','psql','-U','ledgerx','-d','ledgerx','-v','ON_ERROR_STOP=1','-c',`UPDATE users SET role='${role}' WHERE email='${email}';`], {cwd:'..'});
  await page.goto('/');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button',{name:'Sign in',exact:true}).click();
  await expect(page.getByRole('heading',{name:'Monitoring',exact:true})).toBeVisible();
  await expect(page.getByRole('heading',{name:'Flagged payments'})).toBeVisible();
  await expect(page.getByRole('button',{name:'Details',exact:true})).toHaveCount(0);
  await expect(page.getByRole('button',{name:'Notifications',exact:true})).toHaveCount(0);
  await page.getByRole('button',{name:'Refresh',exact:true}).click();
  await page.getByRole('button',{name:'Audit log',exact:true}).click();
  await expect(page.getByRole('heading',{name:'Audit log',exact:true})).toBeVisible();
  await page.getByRole('button',{name:'Analysis',exact:true}).click();
  await page.getByRole('button',{name:'Analyze',exact:true}).click();
  await expect(page.getByRole('heading',{name:'Investigation summary'})).toHaveCount(0);
  await page.getByLabel('Ask about flagged transactions').fill('Summarize DEPOSIT alerts');
  await page.getByRole('button',{name:'Analyze',exact:true}).click();
  await expect(page.getByText('Advisory only · Local rules')).toBeVisible();
  await page.getByRole('button',{name:'Audit log',exact:true}).click();
  await page.getByRole('button',{name:'Refresh',exact:true}).click();
  await expect(page.locator('.row').filter({hasText:'COMPLIANCE_ANALYSIS'}).first()).toBeVisible();
  const session = await (await request.post('/api/auth/login',{data:{email,password}})).json();
  for (const path of ['accounts','payments','beneficiaries','schedules','statement','notifications'])
    expect((await request.get('/api/'+path,{headers:{Authorization:'Bearer '+session.accessToken}})).status()).toBe(403);
  expect((await request.post('/api/ops/analysis',{headers:{Authorization:'Bearer '+session.accessToken},data:{question:' '}})).status()).toBe(400);
  await page.reload();
  await expect(page.getByRole('heading',{name:'Monitoring',exact:true})).toBeVisible();
  await page.getByRole('button',{name:'Sign out',exact:true}).click();
  await expect(page.getByRole('heading',{name:'Sign in',exact:true})).toBeVisible();
});
