import request, { unwrapPage, unwrapResponse, type PageResponse } from '../request'

export interface ProductCodeLedgerRow {
  rowKey:string
  specificCode:string
  productId:number|null
  productName:string|null
  productCode:string|null
  nPrefix:string
  mPrefix:string
  state:'reserved'|'referenced'|'released'|'proposed'|'confirmed'|'invalid_held'|'historical'|'conflict'
  referenced:boolean
  reservedBy:string
  reservedAt:string
  referencedAt:string|null
  sourceSystem:string
  sourceRecordId:string|null
  metadata:string|Record<string,unknown>
  conflicts:string
  conflictDetails:string|Array<{type:string;details?:unknown}>|Record<string,unknown>
}

export interface ProductSpecificCodeStatus {
  productId:number
  specificCode:string
  state:'missing'|'reserved'|'referenced'|'locked'|'legacy'|'conflict'
  editable:boolean
  referenced:boolean
  reason:string
}

export async function getProductSpecificCodeStatus(productId:number):Promise<ProductSpecificCodeStatus> {
  return unwrapResponse(await request.get(`/products/${productId}/product-specific-code-status`))
}

export async function getProductCodeLedger(query:{keyword?:string;page:number;size:number}):Promise<PageResponse<ProductCodeLedgerRow>> {
  return unwrapPage(await request.get('/products/product-code-ledger',{params:query}))
}
