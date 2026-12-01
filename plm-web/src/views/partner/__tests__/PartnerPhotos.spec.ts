import {flushPromises,mount,type VueWrapper} from '@vue/test-utils'
import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest'
import {defineComponent} from 'vue'
import {createPinia,setActivePinia} from 'pinia'
import {useUserStore} from '@/stores/user'
import PartnerPhoto from '../PartnerPhoto.vue'
import PartnerFilePreview from '../PartnerFilePreview.vue'
import SelectionImportPhoto from '../selection/SelectionImportPhoto.vue'
import {authorizedBlobs} from '@/utils/authorizedBlobQueue'
const api=vi.hoisted(()=>({sampleIdentityPhoto:vi.fn(),fileBlob:vi.fn(),saveBlob:vi.fn(),metadata:vi.fn(),selectionImportImage:vi.fn(),catalogImportImage:vi.fn()}))
vi.mock('@/api/modules/sampleManagement',()=>({sampleIdentityPhoto:api.sampleIdentityPhoto}))
vi.mock('@/api/modules/partner',()=>({fileBlob:api.fileBlob,saveBlob:api.saveBlob}))
vi.mock('@/api/modules/attachment',()=>({getAttachmentPreviewMetadata:api.metadata}))
vi.mock('@/api/modules/partnerSelections',()=>({selectionImportImage:api.selectionImportImage,catalogSourceFileClient:{selectionImportImage:api.catalogImportImage}}))
const photo=()=>new Blob(['image'],{type:'image/jpeg'})
function deferred(){let resolve!:(blob:Blob)=>void;const promise=new Promise<Blob>(yes=>{resolve=yes});return {promise,resolve}}
const wrappers:VueWrapper[]=[]
const originalCreate=Object.getOwnPropertyDescriptor(URL,'createObjectURL'),originalRevoke=Object.getOwnPropertyDescriptor(URL,'revokeObjectURL')
let sequence=0
const create=vi.fn(()=>`blob:photo-${++sequence}`),revoke=vi.fn()
beforeEach(()=>{authorizedBlobs.clear();vi.clearAllMocks();localStorage.clear();setActivePinia(createPinia());useUserStore().token='qa-preview';localStorage.setItem('plm_token','qa-preview');api.metadata.mockReset().mockImplementation((attachmentId:number)=>Promise.resolve({attachmentId,previewable:true,previewType:'image',previewStatus:'ready'}));sequence=0;Object.defineProperty(URL,'createObjectURL',{configurable:true,value:create});Object.defineProperty(URL,'revokeObjectURL',{configurable:true,value:revoke});api.sampleIdentityPhoto.mockResolvedValue(photo());api.fileBlob.mockResolvedValue(photo());api.selectionImportImage.mockResolvedValue(photo())})
afterEach(async()=>{for(const wrapper of wrappers.splice(0))if(wrapper.exists())wrapper.unmount();authorizedBlobs.clear();await flushPromises();if(originalCreate)Object.defineProperty(URL,'createObjectURL',originalCreate);if(originalRevoke)Object.defineProperty(URL,'revokeObjectURL',originalRevoke)})
function startPhoto(id=7,allowRetry=true){const wrapper=mount(PartnerPhoto,{props:{id,allowRetry}});wrappers.push(wrapper);return wrapper}

describe('real authenticated photo states',()=>{
 it('loads a ledger thumbnail through its identity only when it approaches the viewport',async()=>{
  let intersects:(entries:Partial<IntersectionObserverEntry>[])=>void=()=>{}
  const disconnect=vi.fn()
  vi.stubGlobal('IntersectionObserver',class {
   constructor(callback:typeof intersects){intersects=callback}
   observe(){} disconnect=disconnect
  })
  try{
   const wrapper=mount(PartnerPhoto,{props:{id:7,sampleIdentityId:71,lazy:true}});wrappers.push(wrapper)
   await flushPromises();intersects([{isIntersecting:false}]);await flushPromises()
   expect(api.sampleIdentityPhoto).not.toHaveBeenCalled()
   intersects([{isIntersecting:true}]);await flushPromises()
   expect(api.sampleIdentityPhoto).toHaveBeenCalledExactlyOnceWith(71,7,{signal:expect.any(AbortSignal)})
   expect(disconnect).toHaveBeenCalled();expect(wrapper.find('img').exists()).toBe(true)
  }finally{vi.unstubAllGlobals()}
 })
 it('requests the gallery thumbnail variant and clears it after the active browser session changes',async()=>{
  const wrapper=mount(PartnerPhoto,{props:{id:7,imageVariant:'THUMBNAIL'}});wrappers.push(wrapper)
  await flushPromises()
  expect(api.fileBlob).toHaveBeenCalledExactlyOnceWith(7,true,{signal:expect.any(AbortSignal),imageVariant:'THUMBNAIL'})
  const previous=wrapper.get('img').attributes('src')
  localStorage.setItem('plm_token','new-session')
  window.dispatchEvent(new StorageEvent('storage',{key:'plm_token',oldValue:'qa-preview',newValue:'new-session'}))
  await flushPromises()
  expect(revoke).toHaveBeenCalledWith(previous);expect(wrapper.find('img').exists()).toBe(false)
  expect(api.fileBlob).toHaveBeenCalledTimes(1)
 })
 it('previews the sample ledger photo through the same narrow identity permission and releases it without generic file access',async()=>{
  const user=useUserStore();user.profile={userId:81,userName:'Angel',roleCode:'mexico'} as never;user.permissions=['task:arrival']
  const wrapper=mount(PartnerPhoto,{props:{id:7,sampleIdentityId:71,previewable:true},global:{stubs:{ElEmpty:true,ElDialog:{props:['modelValue','title'],template:'<section v-if="modelValue"><h2>{{title}}</h2><slot/></section>'},ElButton:{template:'<button><slot/></button>'}}}});wrappers.push(wrapper)
  await flushPromises();expect(api.sampleIdentityPhoto).toHaveBeenCalledWith(71,7,{signal:expect.any(AbortSignal)})
  await wrapper.get('[aria-label="预览产品图片"]').trigger('click');await flushPromises()
  expect(wrapper.getComponent(PartnerFilePreview).props('sampleIdentityId')).toBe(71);expect(wrapper.find('.preview-image').exists()).toBe(true)
  expect(api.sampleIdentityPhoto).toHaveBeenCalledTimes(1);expect(api.fileBlob).not.toHaveBeenCalled();expect(api.metadata).not.toHaveBeenCalled();expect(wrapper.find('.preview-file-info').exists()).toBe(false)
  await wrapper.setProps({sampleIdentityId:72});await flushPromises();expect(api.sampleIdentityPhoto).toHaveBeenLastCalledWith(72,7,{signal:expect.any(AbortSignal)})
  const preview=wrapper.get('.preview-image').attributes('src');wrapper.getComponent(PartnerFilePreview).vm.$emit('close');await flushPromises()
  expect(wrapper.find('.preview-image').exists()).toBe(false);expect(revoke).toHaveBeenCalledWith(preview);expect(wrapper.find('img').exists()).toBe(true)
  expect(api.fileBlob).not.toHaveBeenCalled();expect(api.metadata).not.toHaveBeenCalled()
 })
 it('opens the shared authorised gallery directly from a thumbnail and releases each previous image on navigation',async()=>{const wrapper=mount(PartnerPhoto,{props:{id:7,previewable:true,previewFiles:[{id:7,name:'第一张'},{id:8,name:'第二张'}]},global:{stubs:{ElEmpty:true,ElDialog:{props:['modelValue','title'],template:'<section v-if="modelValue"><h2>{{title}}</h2><slot/></section>'},ElButton:{template:'<button><slot/></button>'}}}});wrappers.push(wrapper);await flushPromises();await wrapper.get('[aria-label="预览产品图片"]').trigger('click');await flushPromises();expect(wrapper.findComponent(PartnerFilePreview).exists()).toBe(true);expect(wrapper.text()).toContain('第一张');expect(api.fileBlob).toHaveBeenCalledTimes(1);const previous=wrapper.get('.preview-image').attributes('src');await wrapper.findAll('button').find(button=>button.text()==='下一张')!.trigger('click');await flushPromises();expect(wrapper.text()).toContain('第二张');expect(api.fileBlob).toHaveBeenLastCalledWith(8,true,{signal:expect.any(AbortSignal)});expect(revoke).toHaveBeenCalledWith(previous)})
 it('keeps sized loading placeholders and downloads a shared file once for two mounted photos',async()=>{
  const pending=deferred();api.fileBlob.mockReturnValue(pending.promise)
  const a=startPhoto(),b=startPhoto();expect(a.get('.partner-photo').attributes('aria-busy')).toBe('true');expect(a.text()).toContain('加载中')
  await flushPromises();expect(api.fileBlob).toHaveBeenCalledTimes(1);expect(api.fileBlob).toHaveBeenCalledWith(7,true,{signal:expect.any(AbortSignal)})
  pending.resolve(photo());await flushPromises();expect(a.get('img').attributes('src')).not.toBe(b.get('img').attributes('src'));expect(create).toHaveBeenCalledTimes(2)
  a.unmount();expect(revoke).toHaveBeenCalledTimes(1);expect(b.find('img').exists()).toBe(true)
 })
 it('shows a retry button after timeout instead of silently removing the image',async()=>{
  api.fileBlob.mockRejectedValueOnce({code:'ECONNABORTED'});const wrapper=startPhoto();await flushPromises()
  expect(wrapper.get('.partner-photo').attributes('title')).toBe('加载超时，请重试');expect(wrapper.text()).toContain('图片失败')
  await wrapper.get('button').trigger('click');await flushPromises();expect(api.fileBlob).toHaveBeenCalledTimes(2);expect(wrapper.find('img').exists()).toBe(true)
 })
 it('does not introduce nested buttons when an existing row owns the click target',async()=>{
  api.fileBlob.mockRejectedValue(new Error('temporary'))
  const wrapper=mount(defineComponent({components:{PartnerPhoto},template:'<button aria-label="打开图片与附件"><PartnerPhoto :id="9" :allow-retry="false"/></button>'}));wrappers.push(wrapper);await flushPromises()
  expect(wrapper.findAll('button')).toHaveLength(1);expect(wrapper.text()).toContain('打开重试')
 })
 it('ignores an old id response, releases the previous URL and never creates a URL after unmount',async()=>{
  const old=deferred();api.fileBlob.mockImplementation((id:number)=>id===7?old.promise:Promise.resolve(photo()))
  const wrapper=startPhoto();await flushPromises();await wrapper.setProps({id:8});await flushPromises();const current=wrapper.get('img').attributes('src')
  old.resolve(photo());await flushPromises();expect(wrapper.get('img').attributes('src')).toBe(current);expect(create).toHaveBeenCalledTimes(1)
  wrapper.unmount();expect(revoke).toHaveBeenCalledWith(current)
  const late=deferred();api.fileBlob.mockReturnValue(late.promise);const gone=startPhoto(10);await flushPromises();gone.unmount();late.resolve(photo());await flushPromises();expect(create).toHaveBeenCalledTimes(1)
 })
 it('invalidates a decoded-bad image before manual retry and releases its object URL',async()=>{
  const wrapper=startPhoto();await flushPromises();const original=wrapper.get('img').attributes('src');await wrapper.get('img').trigger('error')
  expect(revoke).toHaveBeenCalledWith(original);expect(wrapper.find('img').exists()).toBe(false);await wrapper.get('button').trigger('click');await flushPromises();expect(api.fileBlob).toHaveBeenCalledTimes(2)
 })
 it('uses the same states for staged images, preserves the public props and retries a non-image Blob',async()=>{
  api.selectionImportImage.mockResolvedValueOnce(new Blob(['wrong'],{type:'application/json'}))
  const wrapper=mount(SelectionImportPhoto,{props:{id:2,jobId:'current-job',imageId:'source-image',name:'源图'},global:{stubs:{ElImage:{props:['src','alt'],template:'<img :src="src" :alt="alt"/>'}}}});wrappers.push(wrapper)
  expect(wrapper.text()).toContain('图片加载中');await flushPromises();expect(wrapper.text()).toContain('加载失败')
  await wrapper.get('button').trigger('click');await flushPromises();expect(api.selectionImportImage).toHaveBeenCalledTimes(2);expect(api.selectionImportImage).toHaveBeenLastCalledWith(2,'current-job','source-image',{signal:expect.any(AbortSignal)});expect(wrapper.get('img').attributes('alt')).toBe('源图')
 })
 it('keeps catalog-source images in their own authorised cache and preserves the same visible failure retry',async()=>{
  api.catalogImportImage.mockRejectedValueOnce(new Error('temporary')).mockResolvedValue(photo())
  const wrapper=mount(SelectionImportPhoto,{props:{id:2,jobId:'current-job',imageId:'source-image',name:'供应商原图',context:'catalog'},global:{stubs:{ElImage:{props:['src','alt'],template:'<img :src="src" :alt="alt"/>'}}}});wrappers.push(wrapper);await flushPromises()
  expect(wrapper.text()).toContain('加载失败');expect(api.selectionImportImage).not.toHaveBeenCalled();await wrapper.get('button').trigger('click');await flushPromises()
  expect(api.catalogImportImage).toHaveBeenCalledTimes(2);expect(wrapper.get('img').attributes('alt')).toBe('供应商原图')
 })
})
