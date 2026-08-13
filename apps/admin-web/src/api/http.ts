import axios from 'axios'

type CsrfTokenProvider = () => string | null
type UnauthorizedHandler = () => void

let getCsrfToken: CsrfTokenProvider = () => null
let handleUnauthorized: UnauthorizedHandler = () => undefined

export function configureHttpAuth(
  csrfTokenProvider: CsrfTokenProvider,
  unauthorizedHandler: UnauthorizedHandler,
): void {
  getCsrfToken = csrfTokenProvider
  handleUnauthorized = unauthorizedHandler
}

const http = axios.create({
  baseURL: '/api/v1/admin',
  withCredentials: true,
  timeout: 15_000,
})

const mutatingMethods = new Set(['post', 'put', 'patch', 'delete'])

http.interceptors.request.use((config) => {
  const method = config.method?.toLowerCase()
  const csrfToken = getCsrfToken()
  if (method && mutatingMethods.has(method) && csrfToken) {
    config.headers.set('X-CSRF-Token', csrfToken)
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  (error: unknown) => {
    if (axios.isAxiosError(error) && error.response?.status === 401) {
      handleUnauthorized()
    }
    return Promise.reject(error)
  },
)

export default http
