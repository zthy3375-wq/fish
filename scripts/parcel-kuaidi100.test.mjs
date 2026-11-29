import {test} from 'vitest';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {lookupPickupCode, lookupTracking} from './parcel-kuaidi100.mjs';

const input = {carrier: 'jtexpress', trackingNumber: 'TEST00001', receiverPhone: '13000000000'};
const credentials = {key: 'test-only-key', secret: 'test-only-secret'};
const result = {kuaidicom: input.carrier, kuaidinum: input.trackingNumber, pickUpCode: '001-5', pickUpStation: '测试站'};
const mock = body => async () => Response.json(body);

test('query follows the published entitlements, form and response mapping', async () => {
  const code = await lookupPickupCode(input, credentials, {
    now: () => 1800000000000,
    fetcher: async (url, init) => {
      assert.equal(url, 'https://api.kuaidi100.com/pickupCode/query');
      assert.equal(init.method, 'POST');
      assert.equal(init.redirect, 'error');
      const {param, t, key, sign, method} = Object.fromEntries(init.body);
      assert.equal(method, 'pickupCodeQuery');
      assert.equal(key, credentials.key);
      assert.equal(t, '1800000000000');
      assert.deepEqual(JSON.parse(param), {kuaidicom: input.carrier, kuaidinum: input.trackingNumber, receiverPhone: input.receiverPhone});
      assert.equal(sign, createHash('md5').update(param + t + key + credentials.secret).digest('hex').toUpperCase());
      assert.equal(init.body.toString().includes(credentials.secret), false);
      return Response.json({code: 200, success: true, data: result});
    },
  });
  assert.equal(code.pickupCode, '001-5');
  assert.equal(code.station, '测试站');
});

test('refuses unregistered requests and does not accept codes for a different waybill', async () => {
  await assert.rejects(lookupPickupCode(input, credentials, {fetcher: mock({code: 10005, success: false})}), {code: 'not_subscribed'});
  await assert.rejects(lookupPickupCode(input, credentials, {fetcher: mock({code: 30002, success: false})}), {code: 'invalid_signature'});
  await assert.rejects(lookupPickupCode(input, credentials, {fetcher: mock({
    code: 200, success: true, data: {...result, kuaidinum: 'TEST00002'},
  })}), {code: 'waybill_mismatch'});
});

const trackingCredentials = {customer: 'test-customer', key: 'test-only-key'};
const trackingReply = {status: '200', state: '0', nu: input.trackingNumber, com: input.carrier,
  data: [{ftime: '2026-11-29 10:00:00', context: '合成测试节点'}]};

test('signs the real-time tracking form and verifies the returned shipment', async () => {
  const result = await lookupTracking(input, trackingCredentials, {fetcher: async (url, options) => {
    assert.equal(url, 'https://poll.kuaidi100.com/poll/query.do');
    const {sign, param, customer} = Object.fromEntries(options.body);
    assert.deepEqual(JSON.parse(param), {com: input.carrier, num: input.trackingNumber, phone: input.receiverPhone, show: '0', order: 'desc'});
    assert.equal(options.method, 'POST');
    assert.equal(customer, trackingCredentials.customer);
    assert.equal(sign, createHash('md5').update(param + trackingCredentials.key + customer).digest('hex').toUpperCase());
    assert.equal(options.body.has('key'), false);
    return Response.json(trackingReply);
  }});
  assert.deepEqual(result, {trackingNumber: input.trackingNumber, carrier: input.carrier, state: '0',
    trace: [{time: trackingReply.data[0].ftime, description: '合成测试节点'}]});
});

test('a bare waybill uses only one unambiguous carrier when detection is enabled', async () => {
  const requests = [];
  const result = await lookupTracking({trackingNumber: input.trackingNumber, detectCarrier: true}, trackingCredentials, {
    fetcher: async (url, options) => {
      requests.push(url);
      if (requests.length === 1) {
        assert.equal(url, 'https://www.kuaidi100.com/autonumber/auto');
        assert.deepEqual(Object.fromEntries(options.body), {num: input.trackingNumber, key: trackingCredentials.key});
        return Response.json([{comCode: input.carrier}]);
      }
      assert.equal(url, 'https://poll.kuaidi100.com/poll/query.do');
      return Response.json(trackingReply);
    },
  });
  assert.equal(requests.length, 2);
  assert.equal(result.carrier, input.carrier);
  let calls = 0;
  await assert.rejects(lookupTracking({trackingNumber: input.trackingNumber, detectCarrier: true}, trackingCredentials,
    {fetcher: async () => { calls++; return Response.json([{comCode: 'yuantong'}, {comCode: 'shentong'}]); }}), {code: 'ambiguous_carrier'});
  assert.equal(calls, 1);
});

test('rejects unverified responses and incomplete waybills without reporting a successful lookup', async () => {
  for (const [body, code] of [
    [{returnCode: '400', result: false}, 'tracking_rejected_400'],
    [{...trackingReply, nu: 'ANOTHER001'}, 'waybill_mismatch'],
    [{...trackingReply, data: []}, 'no_tracking_events'],
    [{...trackingReply, data: [{ftime: '2026-11-29'}]}, 'invalid_response'],
  ]) {
    await assert.rejects(lookupTracking(input, trackingCredentials, {fetcher: mock(body)}), {code});
  }
  const offline = {fetcher: () => assert.fail('invalid or masked input must not reach the provider')};
  await assert.rejects(lookupTracking({...input, trackingNumber: 'TEST***1'}, trackingCredentials, offline), {code: 'invalid_waybill'});
  await assert.rejects(lookupTracking(input, {}, offline), {code: 'missing_credentials'});
  await assert.rejects(lookupTracking({trackingNumber: input.trackingNumber}, trackingCredentials, offline), {code: 'carrier_required'});
});
