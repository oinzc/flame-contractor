import { handleWebsiteRequest, type CacheLike } from './release.ts'

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const defaultCache = (caches as unknown as { default?: CacheLike }).default
    return handleWebsiteRequest(request, env, ctx, {
      cache: defaultCache,
      fetchFn: globalThis.fetch,
    })
  },
} satisfies ExportedHandler<Env>
