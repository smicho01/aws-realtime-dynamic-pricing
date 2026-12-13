/**
 * Access tokens of one Cognito app client (OAuth2 client credentials grant), cached in the
 * memory of the Vite dev server. One token serves every request until five minutes before it
 * expires: Cognito charges per token issued, never per request. Concurrent requests share one
 * pending fetch instead of each asking for a token.
 */

const refreshMarginMs = 5 * 60 * 1000;

export interface ClientCredentials {
  tokenUrl: string;
  clientId: string;
  clientSecret: string;
}

interface TokenResponse {
  access_token: string;
  expires_in: number;
}

export class AccessTokens {
  private token?: string;
  private expiresAt = 0;
  private pending?: Promise<string>;
  fetched = 0;

  constructor(
    private readonly credentials: ClientCredentials,
    private readonly now: () => number = Date.now,
    private readonly fetchFn: typeof fetch = fetch,
  ) {}

  async current(): Promise<string> {
    if (this.token && this.now() < this.expiresAt) {
      return this.token;
    }
    this.pending ??= this.fetchToken().finally(() => {
      this.pending = undefined;
    });
    return this.pending;
  }

  invalidate(): void {
    this.token = undefined;
  }

  private async fetchToken(): Promise<string> {
    const { tokenUrl, clientId, clientSecret } = this.credentials;
    const response = await this.fetchFn(tokenUrl, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        Authorization: `Basic ${Buffer.from(`${clientId}:${clientSecret}`).toString('base64')}`,
      },
      body: new URLSearchParams({ grant_type: 'client_credentials' }),
    });
    if (!response.ok) {
      throw new Error(`The token endpoint answered ${response.status}`);
    }
    const body = (await response.json()) as TokenResponse;
    this.token = body.access_token;
    this.expiresAt = this.now() + body.expires_in * 1000 - refreshMarginMs;
    this.fetched += 1;
    return this.token;
  }
}
