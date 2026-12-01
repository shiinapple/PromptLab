import { reactive, shallowRef } from 'vue'
import { authListeners, errorMessage } from '../practice/api'
import { deleteAccount, detectAccountMode, login, logout, me, register, type Profile } from '../practice/account'
import { browserStorage, ConnectionStore, type ConnectionProfile } from '../model/connection'
import { DirectTransport } from '../model/direct'

/** 模型连接（地址、Model ID、Key 的保存规则）沿用原前端的存储约定。 */
export const connection = new ConnectionStore(browserStorage('localStorage'), browserStorage('sessionStorage'), location.origin)
export const transport = new DirectTransport(location.origin)
/** 与 connection.profile 同步，供顶栏和弹窗响应式读取。 */
export const profile = shallowRef<ConnectionProfile | undefined>(undefined)

export const session = reactive({
  /** loading：启动检查；guest：需要登录；user：账号模式已登录；local：本地练习模式 */
  state: 'loading' as 'loading' | 'guest' | 'user' | 'local',
  email: '',
  error: '',
  busy: false,
})

export const syncProfile = () => { profile.value = connection.profile }

function signedIn(user: Profile) {
  session.state = 'user'
  session.email = user.email
  connection.selectAccount(user.userId)
  syncProfile()
}

export async function bootstrap() {
  try {
    if (!(await detectAccountMode())) {
      session.state = 'local'
      connection.selectAccount('local-practice')
      syncProfile()
      return
    }
    signedIn(await me())
  } catch {
    session.state = 'guest'
  }
}

export async function signIn(email: string, password: string, registering: boolean) {
  session.busy = true
  session.error = ''
  try {
    if (registering) await register(email, password)
    else await login(email, password)
    signedIn(await me())
  } catch (err) {
    session.error = errorMessage(err)
  } finally {
    session.busy = false
  }
}

export async function signOut() {
  try {
    await logout()
  } finally {
    connection.clearKey()
    session.state = 'guest'
    syncProfile()
  }
}

// 业务接口返回 AUTH_REQUIRED（会话过期）时回到登录页。
authListeners.add(() => {
  if (session.state === 'user') session.state = 'guest'
})

/** 删除账号：服务端立即删除并撤销会话，本地只保留未登录状态。 */
export async function removeAccount() {
  await deleteAccount()
  connection.remove()
  session.state = 'guest'
  session.email = ''
  syncProfile()
}
