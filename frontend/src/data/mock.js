// Mock data. Shapes match what the Spring Boot API is expected to return.
export const repositories = [
  { id: 'shop', name: 'shop-service', url: 'https://github.com/acme/shop-service', language: 'Java 21', branch: 'main', status: 'Ready' },
  { id: 'auth', name: 'auth-gateway', url: 'https://github.com/acme/auth-gateway', language: 'Java 17', branch: 'main', status: 'Ready' },
  { id: 'stock', name: 'inventory-core', url: 'https://github.com/acme/inventory-core', language: 'Java 17', branch: 'develop', status: 'Needs attention' },
]

// [production class, test class, number of test methods]
const projects = {
  shop: {
    classes: [['PriceCalculator', 'PriceCalculatorTest', 8], ['CartService', 'CartServiceTest', 6], ['CheckoutController', 'CheckoutControllerTest', 5], ['UserService', 'UserServiceTest', 9], ['EmailSender', 'EmailSenderTest', 4]],
    methods: ['applyDiscount()', 'totalWithTax()'],
    failure: { test: 'CartServiceTest', method: 'appliesDiscountToCartTotal', message: 'expected: <90.00> but was: <81.00>', trace: 'org.opentest4j.AssertionFailedError: expected: <90.00> but was: <81.00>\n\tat com.acme.shop.CartServiceTest.appliesDiscountToCartTotal(CartServiceTest.java:42)\n\tat com.acme.shop.CartService.total(CartService.java:31)\n\tat com.acme.shop.PriceCalculator.applyDiscount(PriceCalculator.java:18)' },
  },
  auth: {
    classes: [['TokenValidator', 'TokenValidatorTest', 7], ['SessionService', 'SessionServiceTest', 6], ['LoginController', 'LoginControllerTest', 4], ['RoleMapper', 'RoleMapperTest', 5], ['AuditLogger', 'AuditLoggerTest', 3]],
    methods: ['validate()', 'isExpired()'],
    failure: { test: 'SessionServiceTest', method: 'rejectsExpiredToken', message: 'Expected TokenExpiredException to be thrown', trace: 'org.opentest4j.AssertionFailedError: Expected TokenExpiredException to be thrown\n\tat com.acme.auth.SessionServiceTest.rejectsExpiredToken(SessionServiceTest.java:57)\n\tat com.acme.auth.TokenValidator.isExpired(TokenValidator.java:44)' },
  },
  stock: {
    classes: [['StockLedger', 'StockLedgerTest', 9], ['ReorderPolicy', 'ReorderPolicyTest', 5], ['WarehouseService', 'WarehouseServiceTest', 7], ['SupplierClient', 'SupplierClientTest', 4], ['ReportExporter', 'ReportExporterTest', 6]],
    methods: ['reserve()', 'release()'],
    failure: { test: 'WarehouseServiceTest', method: 'releasesStockOnCancel', message: 'expected: <12> but was: <10>', trace: 'org.opentest4j.AssertionFailedError: expected: <12> but was: <10>\n\tat com.acme.stock.WarehouseServiceTest.releasesStockOnCancel(WarehouseServiceTest.java:73)\n\tat com.acme.stock.StockLedger.release(StockLedger.java:52)' },
  },
}

// id, repo, branch, commit, minutes ago not needed: fixed ISO dates; fails?
const runs = [
  ['A-1048', 'shop', 'feature/discounts', '9f3c2a1', '2026-12-25T09:12', true],
  ['A-1047', 'auth', 'fix/token-expiry', '41be7d0', '2026-12-24T17:40', false],
  ['A-1046', 'stock', 'develop', 'c7a90fe', '2026-12-23T11:05', true],
  ['A-1045', 'shop', 'main', '2d18b6c', '2026-12-22T15:22', false],
  ['A-1044', 'auth', 'main', 'e05f913', '2026-12-21T10:48', false],
  ['A-1043', 'shop', 'refactor/cart', '77aa310', '2026-12-20T13:30', false],
  ['A-1042', 'stock', 'feature/reorder', 'b3c4d5e', '2026-12-19T18:02', false],
]

const NAMES = ['handlesTypicalInput', 'handlesEmptyInput', 'rejectsInvalidInput', 'roundsCorrectly', 'keepsStateConsistent', 'handlesBoundaryValue', 'isIdempotent', 'logsOutcome', 'recoversFromError']

// The first class changes, the next two depend on it, the rest are unaffected.
export function buildReport([id, repoId, branch, commit, date, fails]) {
  const p = projects[repoId]
  const repo = repositories.find((r) => r.id === repoId)
  const [changed, mid, top, ...rest] = p.classes.map((c) => c[0])
  const selected = p.classes.slice(0, 3).map(([prod, test, n], i) => ({
    test, prod,
    reason: [`Directly tests ${changed}, which was modified.`, `${mid} calls ${changed}.${p.methods[0].replace('()', '')}().`, `${top} reaches ${changed} through ${mid}.`][i],
    cases: Array.from({ length: n }, (_, j) => {
      const failed = fails && test === p.failure.test && j === 0
      return { name: failed ? p.failure.method : NAMES[j], status: failed ? 'Failed' : 'Passed', ms: 40 + ((j * 137 + i * 61) % 380), ...(failed && { message: p.failure.message, trace: p.failure.trace }) }
    }),
  })).map((s) => ({ ...s, status: s.cases.some((c) => c.status === 'Failed') ? 'Failed' : 'Passed' }))
  const skipped = p.classes.slice(3).map(([prod, test, n]) => ({ test, prod, n, reason: `${prod} has no dependency path to ${changed}.` }))
  const cases = selected.flatMap((s) => s.cases)
  const failed = cases.filter((c) => c.status === 'Failed').length
  return {
    id, repoId, repo: repo.name, branch, commit, date, base: repo.branch,
    status: failed ? 'Failed' : 'Passed',
    files: [{ file: `${changed}.java`, type: 'Modified', methods: p.methods }, { file: `${selected[0].test}.java`, type: 'Modified', methods: [p.failure.method + '()'] }],
    classes: { changed, affected: [mid, top], unaffected: rest },
    selected, skipped,
    totals: { files: 2, affected: 3, selected: cases.length, skipped: skipped.reduce((a, s) => a + s.n, 0), passed: cases.length - failed, failed },
    duration: cases.reduce((a, c) => a + c.ms, 0),
    ai: {
      why: `The ${selected.length} selected test classes are the only ones with a dependency path to ${changed}.`,
      changed: `${p.methods.join(' and ')} in ${changed} were modified.`,
      impact: `${mid} and ${top} depend on ${changed}, so their behaviour may differ.`,
      failure: failed ? `${p.failure.method} failed with "${p.failure.message}". The result no longer matches what the test expects after the change to ${changed}. Check whether the new behaviour is intended.` : null,
    },
  }
}

export const reports = runs.map(buildReport)
