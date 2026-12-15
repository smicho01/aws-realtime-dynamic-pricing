import type { IncomingMessage, ServerResponse } from 'node:http';
import type { Connect, Plugin } from 'vite';
import { AccessTokens, type ClientCredentials } from './accessTokens.ts';

/**
 * Lets the demo UI call the API without ever holding a secret or a token.
 *
 * The browser calls /api/... on the Vite dev server (same origin, no CORS). This middleware,
 * running in Node, adds the access token of the demo-ui app client and forwards the call to
 * the API. The client secret comes from environment variables without the VITE_ prefix, which
 * Vite never puts into the bundle; scripts/run-ui.sh sets them from the stack.
 *
 * Only the calls the page makes are forwarded (GET /products..., POST /events), so the proxy is
 * no open door to anything else the token could reach. Requests from another origin are refused:
 * any web page open in the same browser could otherwise send events through it.
 */

const mountPath = '/api';
const maxBodyBytes = 1024 * 1024;
const allowedCalls: ReadonlyArray<{ method: string; path: RegExp }> = [
  { method: 'GET', path: /^\/products(\/[\w-]+(\/(demand|price-history))?|\/trending)?$/ },
  { method: 'POST', path: /^\/events$/ },
];

export interface ApiProxySettings extends ClientCredentials {
  apiUrl: string;
}

export function apiProxySettingsFromEnvironment(env: NodeJS.ProcessEnv): ApiProxySettings | undefined {
  const { API_URL, COGNITO_TOKEN_URL, COGNITO_CLIENT_ID, COGNITO_CLIENT_SECRET } = env;
  if (!API_URL || !COGNITO_TOKEN_URL || !COGNITO_CLIENT_ID || !COGNITO_CLIENT_SECRET) {
    return undefined;
  }
  if (!isSafeApiUrl(API_URL)) {
    throw new Error('API_URL must start with https:// (plain http only for localhost): the proxy adds an access token to every call.');
  }
  return {
    apiUrl: API_URL.replace(/\/+$/, ''),
    tokenUrl: COGNITO_TOKEN_URL,
    clientId: COGNITO_CLIENT_ID,
    clientSecret: COGNITO_CLIENT_SECRET,
  };
}

function isSafeApiUrl(apiUrl: string): boolean {
  const { protocol, hostname } = new URL(apiUrl);
  return protocol === 'https:' || (protocol === 'http:' && (hostname === 'localhost' || hostname === '127.0.0.1'));
}

export function apiProxy(settings: ApiProxySettings | undefined): Plugin {
  return {
    name: 'dynamic-pricing-api-proxy',
    apply: 'serve',
    configureServer(server) {
      if (!settings) {
        server.config.logger.warn(
          'No API credentials in the environment: /api answers 503. Start the UI with ./scripts/run-ui.sh <environment>.',
        );
      }
      server.middlewares.use(mountPath, createApiProxyHandler(settings));
    },
  };
}

export function createApiProxyHandler(
  settings: ApiProxySettings | undefined,
  tokens = settings ? new AccessTokens(settings) : undefined,
  fetchFn: typeof fetch = fetch,
): Connect.NextHandleFunction {
  return (request, response) => {
    void handle(request, response, settings, tokens, fetchFn).catch(() => {
      sendProblem(response, 502, 'The API or the token endpoint cannot be reached.');
    });
  };
}

async function handle(
  request: IncomingMessage,
  response: ServerResponse,
  settings: ApiProxySettings | undefined,
  tokens: AccessTokens | undefined,
  fetchFn: typeof fetch,
): Promise<void> {
  const method = request.method ?? 'GET';
  const url = new URL(request.url ?? '/', 'http://proxy.invalid');
  if (!allowedCalls.some((call) => call.method === method && call.path.test(url.pathname))) {
    sendProblem(response, 404, `${method} ${url.pathname} is not forwarded to the API.`);
    return;
  }
  const origin = request.headers.origin;
  if (origin !== undefined && origin !== `http://${request.headers.host}`) {
    sendProblem(response, 403, 'Requests from other origins are not forwarded.');
    return;
  }
  if (!settings || !tokens) {
    sendProblem(response, 503, 'The UI was started without API credentials. Use ./scripts/run-ui.sh <environment>.');
    return;
  }

  const body = method === 'POST' ? await readBody(request) : undefined;
  const forward = async () =>
    fetchFn(`${settings.apiUrl}${url.pathname}${url.search}`, {
      method,
      headers: {
        Accept: 'application/json',
        Authorization: `Bearer ${await tokens.current()}`,
        ...(body ? { 'Content-Type': 'application/json' } : {}),
      },
      body,
    });

  let apiResponse = await forward();
  if (apiResponse.status === 401) {
    tokens.invalidate();
    apiResponse = await forward();
  }

  response.statusCode = apiResponse.status;
  const contentType = apiResponse.headers.get('content-type');
  if (contentType) {
    response.setHeader('Content-Type', contentType);
  }
  response.end(Buffer.from(await apiResponse.arrayBuffer()));
}

async function readBody(request: IncomingMessage): Promise<string> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of request) {
    size += (chunk as Buffer).length;
    if (size > maxBodyBytes) {
      throw new Error('Request body too large');
    }
    chunks.push(chunk as Buffer);
  }
  return Buffer.concat(chunks).toString('utf8');
}

function sendProblem(response: ServerResponse, status: number, detail: string): void {
  if (response.headersSent) {
    response.end();
    return;
  }
  response.statusCode = status;
  response.setHeader('Content-Type', 'application/problem+json');
  response.end(JSON.stringify({ type: 'about:blank', status, title: 'Demo UI proxy', detail }));
}
