import request,{unwrapResponse} from '../request'
import type { BomItem } from '@/types/bom'
import { toBomItemSavePayload } from './bom'
import type { ProcessRouteSavePayload } from './process'

export interface RecipeInput {
  requestId:string; name:string; processId:number; colorId:number; outputQuantity:string
  sourceBomId?:number; replacesBomId?:number; revision?:number; items:BomItem[]
}
export interface RecipeReceipt {bomId:number; revision:number; state:string}
export async function saveRecipe(product:number,id:number|undefined,form:RecipeInput) {
  const url=`/products/${product}/boms/engineering-recipes`
  const input={...form,items:form.items.map((item,i)=>toBomItemSavePayload({...item,lineNo:i+1},{moneyEditable:false}))}
  return unwrapResponse<RecipeReceipt>(await (id?request.put(`${url}/${id}`,input):request.post(url,input)))
}
export async function confirmRecipe(product:number,id:number,revision:number) {
  return unwrapResponse<RecipeReceipt>(await request.post(`/products/${product}/boms/engineering-recipes/${id}/confirm`,{revision}))
}
export interface ProductRouteRow {productId:number;productName:string;productCode:string;processId:number|null;processName:string|null;versionNo:string|null;nodes:number}
export async function getEngineeringProducts() {
  return unwrapResponse<ProductRouteRow[]>(await request.get('/process-library/products'))
}
export interface LibraryRoute { templateId:number; name:string }
export async function listLibraryRoutes() {
  return unwrapResponse<LibraryRoute[]>(await request.get('/process-library'))
}
export async function readLibraryRoute(id:number) {
  return unwrapResponse<ProcessRouteSavePayload>(await request.get(`/process-library/${id}`))
}
export async function publishLibraryRoute(process:number,name:string,revision:string) {
  return unwrapResponse<LibraryRoute>(await request.post(`/process-routes/${process}/common-template`,{name,revision}))
}
