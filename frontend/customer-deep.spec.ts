import {test, expect, type Page} from '@playwright/test';
import {randomUUID} from 'node:crypto';
import {readFile} from 'node:fs/promises';

test.setTimeout(120000);
const password='Customer-test-2026!';
const button=(p:Page,n:string)=>p.getByRole('button',{name:n,exact:true});
async function register(p:Page){
 await p.goto('/'); await button(p,'Create a profile').click();
 const email=`customer-${randomUUID()}@example.com`;
 await p.getByLabel('Email').fill(email); await p.getByLabel('Password').fill(password);
 await button(p,'Register').click(); await expect(p.getByRole('heading',{name:'Overview',exact:true})).toBeVisible();
 await expect(p.getByText('Updating ledger…')).toHaveCount(0); return email;
}
async function confirm(p:Page){await button(p,'Confirm').click(); await expect(p.getByRole('dialog')).toHaveCount(0);}
async function account(p:Page,name:string,first=false){await button(p,first?'Open your first account':'New account').click();await p.getByLabel('Name',{exact:true}).fill(name);await confirm(p);await expect(p.locator('.account').filter({hasText:name})).toBeVisible();return (await p.locator('.account').filter({hasText:name}).locator('small').innerText());}
async function payment(p:Page,kind:string,amount:string,reference:string,target?:string){await button(p,kind).click();await p.getByLabel('Amount').fill(amount);await p.getByLabel('Reference (optional)').fill(reference);if(target)await p.getByLabel('Destination account ID').fill(target);await confirm(p);}
async function compensate(p:Page,reference:string,action:string){await button(p,'Activity').click();await p.locator('.row').filter({hasText:reference}).getByRole('button',{name:'Details'}).click();await button(p,action).click();await confirm(p);await button(p,'Overview').click();}

test('customer complete ledger, payees, schedules, CSV, persistence and login',async({page})=>{
 const email=await register(page);
 await expect(page.getByText('No payments to display.')).toBeVisible();
 await button(page,'Notifications').click();await expect(page.getByText('No notifications yet.')).toBeVisible();await button(page,'Close').click();
 await button(page,'Schedules').click();await expect(page.getByText('No scheduled payments.')).toBeVisible();await button(page,'New account').click();await page.keyboard.press('Escape');await button(page,'Overview').click();
 const a=await account(page,'Alpha',true),b=await account(page,'Beta');
 await button(page,'Deposit').click();await page.getByLabel('Amount').fill('0');await button(page,'Confirm').click();await expect(page.getByRole('dialog')).toBeVisible();expect(await page.getByLabel('Amount').evaluate((e:HTMLInputElement)=>e.validity.rangeUnderflow)).toBeTruthy();await page.keyboard.press('Escape');
 await payment(page,'Deposit','1000.55','funding'); await expect(page.locator('.hero h2')).toHaveText('₹1,000.55');
 await payment(page,'Withdrawal','100.10','cash-out');await expect(page.locator('.hero h2')).toHaveText('₹900.45');
 await button(page,'Withdrawal').click();await page.getByLabel('Amount').fill('1000');await button(page,'Confirm').click();await expect(page.getByRole('alert')).toContainText(/fund|balance/i);await page.keyboard.press('Escape');
 await button(page,'Transfer').click();await page.getByLabel('Destination account ID').fill(a);await page.getByLabel('Amount').fill('1');await button(page,'Confirm').click();await expect(page.getByRole('alert')).toBeVisible();await page.keyboard.press('Escape');
 await payment(page,'Transfer','50.25','own-transfer',b);await expect(page.locator('.account').filter({hasText:'Beta'})).toContainText('₹50.25');
 await button(page,'External').click();await expect(page.getByText('Add a beneficiary before sending money.')).toBeVisible();await button(page,'Add beneficiary').click();await page.getByLabel('Name',{exact:true}).fill('Utility');await page.getByLabel('Simulated destination').fill('synthetic-utility');await confirm(page);
 await button(page,'Beneficiaries').click();await expect(page.locator('.row')).toContainText(['Utility']);
 await button(page,'Add beneficiary').click();await page.getByLabel('Name',{exact:true}).fill('Duplicate');await page.getByLabel('Simulated destination').fill('synthetic-utility');await button(page,'Confirm').click();await expect(page.getByRole('alert')).toContainText('Destination already saved');await button(page,'Close').click();
 await button(page,'Overview').click();await payment(page,'External','20.20','utility');await expect(page.locator('.hero h2')).toHaveText('₹880.25');
 await compensate(page,'utility','Reverse');await expect(page.locator('.hero h2')).toHaveText('₹900.45');await button(page,'Activity').click();await expect(page.locator('.row').filter({has:page.locator('.grow > strong').filter({hasText:/^Reverse ·/})}).locator('strong').last()).toHaveText('+₹20.20');await button(page,'Overview').click();
 await compensate(page,'own-transfer','Refund');await expect(page.locator('.account').filter({hasText:'Beta'})).toContainText('₹0.00');
 await button(page,'Schedules').click();
 for(const frequency of ['ONCE','DAILY','WEEKLY']){
 await button(page,'Schedule payment').click();await page.getByLabel('Destination account ID').fill(b);await page.getByLabel('Amount').fill('1.11');await page.getByLabel('First payment').fill('2030-01-02T12:00');await page.getByLabel('Frequency').selectOption(frequency);await confirm(page);
 }
 await expect(page.locator('.row')).toHaveCount(3);await button(page,'Overview').click();await page.locator('.upcoming').click();
 await page.locator('.row').first().getByRole('button',{name:'Cancel',exact:true}).click();await page.keyboard.press('Escape');await expect(button(page,'Cancel')).toHaveCount(3);
 await page.locator('.row').first().getByRole('button',{name:'Cancel',exact:true}).click();await confirm(page);await expect(button(page,'Cancel')).toHaveCount(2);await expect(page.locator('.row').filter({hasText:'Cancelled'})).toHaveCount(1);
 await button(page,'Overview').click();await page.locator('.account').filter({hasText:'Beta'}).click();await expect(page.getByLabel('Filter account')).toHaveValue(b);await expect.soft(page.locator('.row')).toHaveCount(2);
 await page.getByLabel('Filter account').selectOption(a);await expect(page.locator('.row')).toHaveCount(6);await button(page,'Overview').click();await button(page,'View all →').click();await expect(page.getByLabel('Filter account')).toHaveValue('');
 const dl=page.waitForEvent('download');await button(page,'Full statement').click();const downloaded=await dl;expect(downloaded.suggestedFilename()).toBe('ledgerx.csv');const csv=await readFile((await downloaded.path())!,'utf8');
 expect(csv.split('\r\n')[0]).toBe('Timestamp,Payment,Account,Kind,Amount (INR),Status');
 const rows=csv.trim().split('\r\n').slice(1).map(l=>l.split(','));expect(rows).toHaveLength(8);expect(rows.reduce((sum,r)=>sum+Math.round(Number(r[4])*100),0)).toBe(90045);expect(rows.filter(r=>r[2]===b).reduce((sum,r)=>sum+Math.round(Number(r[4])*100),0)).toBe(0);
 await button(page,'Notifications').click();await expect(page.getByRole('dialog')).toContainText(/credited|debited|between|TRANSFER|DEPOSIT/i,{timeout:15000});await page.keyboard.press('Escape');
 await page.reload();await expect(page.getByRole('heading',{name:'Overview',exact:true})).toBeVisible();await expect(page.locator('.hero h2')).toHaveText('₹900.45');await button(page,'Refresh').click();await expect(page.locator('.hero h2')).toHaveText('₹900.45');
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBeTruthy();
 await button(page,'Sign out').click();await expect.soft(page.getByRole('heading',{name:'Sign in',exact:true})).toBeVisible();await page.reload();await expect(page.getByRole('heading',{name:'Sign in',exact:true})).toBeVisible();
 await page.getByLabel('Email').fill(email);await page.getByLabel('Password').fill('wrong-password');await button(page,'Sign in').click();await expect(page.getByRole('alert')).toBeVisible();await page.getByLabel('Password').fill(password);await button(page,'Sign in').click();await expect(page.locator('.hero h2')).toHaveText('₹900.45');
});

test('customer failure states recover and expired session returns to sign in',async({page})=>{
 await register(page);await account(page,'Recovery',true);
 await page.route('**/api/accounts',r=>r.abort(),{times:1});await button(page,'Refresh').click();await expect(page.getByRole('alert')).toContainText('Couldn’t load');await expect(page.locator('.hero')).toHaveCount(0);await button(page,'Try again').click();await expect(page.locator('.hero')).toBeVisible();
 await page.route('**/api/statement',r=>r.fulfill({status:503,json:{message:'Synthetic statement failure'}}),{times:1});await button(page,'Activity').click();await button(page,'Full statement').click();await expect(page.getByRole('alert')).toContainText('Synthetic statement failure');
 await page.route('**/api/notifications',r=>r.abort(),{times:1});await expect(page.getByRole('alert').filter({hasText:'Notifications unavailable'})).toBeVisible({timeout:15000});
 await page.route('**/api/accounts',r=>r.fulfill({status:401,json:{message:'Synthetic expiry'}}));await page.route('**/api/auth/refresh',r=>r.fulfill({status:401,json:{message:'Synthetic expiry'}}));await button(page,'Refresh').click();await expect.soft(page.getByRole('heading',{name:'Sign in',exact:true})).toBeVisible();await expect(page.getByRole('alert')).toContainText('Session expired');
});

test('deposit and withdrawal compensation signs match ledger movement',async({page})=>{
 await register(page);await account(page,'Signs',true);
 await payment(page,'Deposit','100','initial');await payment(page,'Withdrawal','10','withdraw-reverse');
 await compensate(page,'withdraw-reverse','Reverse');await button(page,'Activity').click();await expect(page.locator('.row').filter({has:page.locator('.grow > strong').filter({hasText:/^Reverse ·/})}).locator('strong').last()).toHaveText('+₹10.00');await button(page,'Overview').click();
 await payment(page,'Deposit','5','deposit-refund');await compensate(page,'deposit-refund','Refund');await button(page,'Activity').click();await expect(page.locator('.row').filter({has:page.locator('.grow > strong').filter({hasText:/^Refund ·/})}).locator('strong').last()).toHaveText('−₹5.00');await button(page,'Overview').click();await expect(page.locator('.hero h2')).toHaveText('₹100.00');
});

test('retries preserve payment idempotency and access-token refresh recovers',async({page})=>{
 await register(page);await account(page,'Retry',true);
 const keys:string[]=[];page.on('request',r=>{if(r.url().endsWith('/api/payments')&&r.method()==='POST')keys.push(r.headers()['idempotency-key']);});
 await page.route('**/api/payments',r=>r.abort(),{times:1});await button(page,'Deposit').click();await page.getByLabel('Amount').fill('12.34');await button(page,'Confirm').click();await expect(page.getByRole('alert')).toBeVisible();await button(page,'Confirm').click();await expect(page.getByRole('dialog')).toHaveCount(0);await expect(page.locator('.hero h2')).toHaveText('₹12.34');expect(keys).toHaveLength(2);expect(keys[0]).toBe(keys[1]);
 await page.route('**/api/accounts',r=>r.fulfill({status:401,json:{message:'Synthetic token expiry'}}),{times:1});await button(page,'Refresh').click();await expect(page.locator('.hero h2')).toHaveText('₹12.34');await expect(page.getByRole('alert')).toHaveCount(0);
 await button(page,'Schedules').click();await button(page,'Schedule payment').click();await page.getByLabel('Destination account ID').fill(randomUUID());await page.getByLabel('Amount').fill('1');await page.getByLabel('First payment').fill('2020-01-02T12:00');await button(page,'Confirm').click();await expect(page.getByRole('alert')).toBeVisible();await page.keyboard.press('Escape');
 await button(page,'Overview').click();await button(page,'Transfer').click();await page.getByLabel('Destination account ID').fill(randomUUID());await page.getByLabel('Amount').fill('1');await button(page,'Confirm').click();await expect(page.getByRole('alert')).toContainText(/unavailable|account/i);await page.keyboard.press('Escape');await expect(page.locator('.hero h2')).toHaveText('₹12.34');
});
