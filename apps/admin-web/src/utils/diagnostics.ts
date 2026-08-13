const sensitiveKey = /(password|token|authorization|cookie|secret)/i

export function redactDiagnostic(value: unknown, key = ''): unknown {
  if (sensitiveKey.test(key)) return '********'
  if (typeof value === 'string') {
    return value
      .replace(/([a-z][a-z0-9+.-]*:\/\/)[^\s/@]+@/gi, '$1********@')
      .replace(/([?&][^=\s&]+)=([^&\s]+)/g, '$1=********')
  }
  if (Array.isArray(value)) return value.map((item) => redactDiagnostic(item))
  if (value && typeof value === 'object') {
    return Object.fromEntries(
      Object.entries(value).map(([itemKey, item]) => [itemKey, redactDiagnostic(item, itemKey)]),
    )
  }
  return value
}

export function diagnosticText(value: unknown): string {
  if (value === null || value === undefined || value === '') return ''
  return String(redactDiagnostic(value))
}
