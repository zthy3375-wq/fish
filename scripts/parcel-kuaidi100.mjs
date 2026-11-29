import {createHash} from 'node:crypto';
import {pathToFileURL} from 'node:url';

const pickupEndpoint = 'https://api.kuaidi100.com/pickupCode/query';
const trackingEndpoint = 'https://poll.kuaidi100.com/poll/query.do';
const carrierEndpoint = 'https://www.kuaidi100.com/autonumber/auto';

export class PickupQueryError extends Error {
  constructor(code) {
    super(code);
    this.name = 'PickupQueryError';
    this.code = code;
  }
}

/** The Kuaidi100 business API requires a previously subscribed waybill and recipient authorization. */
export async function lookupPickupCode(input, credentials, {fetcher = fetch, now = Date.now} = {}) {
  const {carrier, trackingNumber, receiverPhone} = input;
  const {key, secret} = credentials;
  if (typeof carrier !== 'string' || !/^[a-z0-9]{1,50}$/.test(carrier) ||
      typeof trackingNumber !== 'string' || !/^[A-Z0-9-]{4,64}$/.test(trackingNumber) ||
      typeof receiverPhone !== 'string' || !/^1[3-9]\d{9}$/.test(receiverPhone)) {
    throw new PickupQueryError('invalid_waybill');
  }
  if (typeof key !== 'string' || typeof secret !== 'string' || !key.trim() || !secret.trim() || key.length > 512 || secret.length > 512) {
    throw new PickupQueryError('missing_credentials');
  }

  const param = JSON.stringify({kuaidicom: carrier, kuaidinum: trackingNumber, receiverPhone});
  const t = String(now());
  const sign = createHash('md5').update(param + t + key + secret, 'utf8').digest('hex').toUpperCase();
  const body = new URLSearchParams({method: 'pickupCodeQuery', key, t, sign, param});
  const data = await postForm(pickupEndpoint, body, fetcher);
  if (String(data?.code) !== '200' || data?.success !== true) {
    const reason = {
      10002: 'recipient_or_carrier_mismatch', 10005: 'not_subscribed',
      30002: 'invalid_signature', 30003: 'invalid_credentials',
    }[String(data?.code)];
    throw new PickupQueryError(reason ?? 'provider_rejected');
  }

  const parcel = data.data;
  if (parcel?.kuaidicom !== carrier || parcel?.kuaidinum !== trackingNumber) throw new PickupQueryError('waybill_mismatch');
  const pickupCode = cleanText(parcel.pickUpCode, 64);
  if (!pickupCode) throw new PickupQueryError('code_not_returned');
  return {
    carrier, trackingNumber, pickupCode,
    station: cleanText(parcel.pickUpStation, 160),
    address: cleanText(parcel.pickUpAddress, 280),
    statusDescription: cleanText(parcel.statusDesc, 160),
  };
}

// The trial tracking product and the prepaid pickup-code product use different signatures.
export async function lookupTracking(input, credentials, {fetcher = fetch} = {}) {
  const {customer, key} = credentials ?? {};
  if (![customer, key].every(value => typeof value === 'string' && value.trim() && value.length <= 512)) {
    throw new PickupQueryError('missing_credentials');
  }
  const num = typeof input?.trackingNumber === 'string' ? input.trackingNumber.trim().toUpperCase() : '';
  if (!/^[A-Z0-9][A-Z0-9-]{3,31}$/.test(num) || !/\d/.test(num)) {
    throw new PickupQueryError('invalid_waybill');
  }
  const phone = input.receiverPhone;
  if (phone !== undefined && (typeof phone !== 'string' || !/^(?:\d{4}|1[3-9]\d{9})$/.test(phone))) {
    throw new PickupQueryError('invalid_phone');
  }
  let com = input.carrier;
  if (com == null && input.detectCarrier === true) {
    const guesses = await postForm(carrierEndpoint, new URLSearchParams({num, key}), fetcher);
    if (!Array.isArray(guesses)) throw new PickupQueryError('carrier_detection_rejected');
    const candidates = guesses.map(row => row?.comCode)
      .filter(code => typeof code === 'string' && /^[a-z0-9]{1,50}$/.test(code));
    const codes = new Set(candidates);
    if (codes.size !== 1) throw new PickupQueryError(codes.size ? 'ambiguous_carrier' : 'unknown_carrier');
    [com] = codes;
  }
  if (typeof com !== 'string' || !/^[a-z0-9]{1,50}$/.test(com)) throw new PickupQueryError('carrier_required');
  const param = JSON.stringify({com, num, ...(phone ? {phone} : {}), show: '0', order: 'desc'});
  const sign = createHash('md5').update(param + key + customer, 'utf8').digest('hex').toUpperCase();
  const data = await postForm(trackingEndpoint, new URLSearchParams({customer, sign, param}), fetcher);
  if (!data || Array.isArray(data) || typeof data !== 'object') throw new PickupQueryError('invalid_response');
  if ((data.returnCode != null && String(data.returnCode) !== '200') || data.result === false || String(data.status) !== '200') {
    const code = String(data.returnCode ?? data.status ?? '');
    throw new PickupQueryError(/^\d{3}$/.test(code) ? 'tracking_rejected_' + code : 'tracking_rejected');
  }
  if (typeof data.nu !== 'string' || data.nu.toUpperCase() !== num || data.com !== com) {
    throw new PickupQueryError('waybill_mismatch');
  }
  if (!Array.isArray(data.data)) throw new PickupQueryError('invalid_response');
  const trace = data.data.map(node => ({
    time: cleanText(node?.ftime, 40) ?? cleanText(node?.time, 40),
    description: cleanText(node?.context, 1024),
  })).filter(node => node.description);
  if (!trace.length) throw new PickupQueryError(data.data.length ? 'invalid_response' : 'no_tracking_events');
  const state = String(data.state ?? '');
  return {trackingNumber: num, carrier: com, state: /^\d{1,4}$/.test(state) ? state : null, trace};
}

async function postForm(endpoint, body, fetcher) {
  let response;
  try {
    response = await fetcher(endpoint, {
      method: 'POST', redirect: 'error', cache: 'no-store', signal: AbortSignal.timeout(10_000),
      headers: {'content-type': 'application/x-www-form-urlencoded', accept: 'application/json'},
      body,
    });
  } catch {
    throw new PickupQueryError('unreachable');
  }
  if (response.status === 429) throw new PickupQueryError('rate_limited');
  if (!response.ok) throw new PickupQueryError('http_error');

  try { return await limitedJson(response); }
  catch { throw new PickupQueryError('invalid_response'); }
}

async function limitedJson(response) {
  const body = response.body?.getReader();
  if (!body) throw new Error('Empty body');
  const decoder = new TextDecoder('utf-8', {fatal: true});
  let size = 0;
  let text = '';
  try {
    for (;;) {
      const {done, value} = await body.read();
      if (done) break;
      size += value.byteLength;
      if (size > 65_536) throw new Error('Oversize response');
      text += decoder.decode(value, {stream: true});
    }
    return JSON.parse(text + decoder.decode());
  } finally { await body.cancel().catch(() => {}); }
}

function cleanText(value, maximum) {
  if (typeof value !== 'string') return undefined;
  const text = value.trim();
  return text && text.length <= maximum && !/[\u0000-\u001f\u007f-\u009f]/.test(text) ? text : undefined;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const mode = process.argv[2];
  if (mode === '--probe-tracking') {
    try {
      const result = await postForm(trackingEndpoint, new URLSearchParams(), fetch);
      if (String(result?.returnCode) !== '400') throw new PickupQueryError('unexpected_probe_response');
      console.log(JSON.stringify({result: 'empty_request_rejected', returnCode: '400', waybillsSent: 0}));
    } catch (error) {
      console.error(JSON.stringify({result: 'failed', reason: error instanceof PickupQueryError ? error.code : 'unreachable'}));
      process.exitCode = 1;
    }
  } else if (!['--live', '--live-tracking'].includes(mode)) {
    console.error('Use --probe-tracking without personal data, or --live-tracking / --live for one authorized waybill. Live calls may consume quota.');
    process.exitCode = 2;
  } else {
    try {
      const chunks = [];
      let length = 0;
      for await (const chunk of process.stdin) {
        length += chunk.length;
        if (length > 4096) throw new PickupQueryError('invalid_input');
        chunks.push(chunk);
      }
      const input = JSON.parse(Buffer.concat(chunks).toString('utf8'));
      // Only result markers leave this process. A trace may include an address or a contact number.
      if (mode === '--live-tracking') {
        const result = await lookupTracking(input, {key: process.env.KUAIDI100_KEY, customer: process.env.KUAIDI100_CUSTOMER});
        console.log(JSON.stringify({result: 'tracking_returned', eventCount: result.trace.length, hasState: result.state !== null}));
      } else {
        const result = await lookupPickupCode(input, {key: process.env.KUAIDI100_KEY, secret: process.env.KUAIDI100_SECRET});
        console.log(JSON.stringify({result: 'pickup_code_returned', codeLength: result.pickupCode.length}));
      }
    } catch (error) {
      console.error(JSON.stringify({result: 'failed', reason: error instanceof PickupQueryError ? error.code : 'invalid_input'}));
      process.exitCode = 1;
    }
  }
}
