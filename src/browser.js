export function isSafariBrowser(userAgent = globalThis.navigator?.userAgent ?? '') {
  return /Version\/[\d.]+.*Safari\//.test(userAgent)
    && !/Chrom(?:e|ium)\/|CriOS\/|FxiOS\/|Edg(?:A|iOS)?\/|OPR\//.test(userAgent);
}
