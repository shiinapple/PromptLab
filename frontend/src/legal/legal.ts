// 隐私政策与服务条款的文本。改文案只需改这里，LegalPage.vue 负责渲染。
// 每段是 [中文, English]；数据项（保留期限等）与后端配置保持一致，改配置时同步修改。

export type LegalKind = 'privacy' | 'terms'
type Bilingual = readonly [zh: string, en: string]
export interface LegalSection { heading: Bilingual; paragraphs: readonly Bilingual[] }
export interface LegalDocument { title: Bilingual; sections: readonly LegalSection[] }

/** 生效日期；条款有实质修改时更新。 */
export const LEGAL_EFFECTIVE_DATE = '2026-12-01'

/** 联系方式（邮箱或网址）。留空时页面不显示“联系我们”一节。 */
export const LEGAL_CONTACT = 'lhr622@qq.com'

/** 地址栏中的 #privacy / #terms 对应的页面；其他 hash 返回 undefined。 */
export function legalKindFromHash(hash: string): LegalKind | undefined {
  const value = hash.replace(/^#\/?/, '')
  return value === 'privacy' || value === 'terms' ? value : undefined
}

const contact: LegalSection[] = LEGAL_CONTACT
  ? [{ heading: ['联系我们', 'Contact'], paragraphs: [[`如有疑问请联系：${LEGAL_CONTACT}`, `Questions: ${LEGAL_CONTACT}`]] }]
  : []

export const LEGAL_DOCUMENTS: Record<LegalKind, LegalDocument> = {
  privacy: {
    title: ['隐私政策', 'Privacy policy'],
    sections: [
      {
        heading: ['我们保存什么', 'What we store'],
        paragraphs: [
          ['账号：邮箱和加盐哈希后的密码（PBKDF2），不保存明文密码。', 'Account: your email and a salted PBKDF2 password hash. Plain-text passwords are never stored.'],
          ['练习数据：草稿、偏好设置、每次运行冻结的请求、模型输出和判题结果。', 'Practice data: drafts, preferences, the frozen request of each run, model output and grading results.'],
          ['会话 Cookie：仅用于保持登录和防止跨站请求伪造，不用于追踪或广告。', 'Session cookie: used only to keep you signed in and to prevent cross-site request forgery, never for tracking or ads.'],
        ],
      },
      {
        heading: ['模型 API Key', 'Model API keys'],
        paragraphs: [
          ['直连模式下，Key 只保存在你的浏览器中，请求由浏览器直接发往你配置的模型服务，不经过本站服务器。模型服务如何处理你的请求，以其自身的隐私政策为准。', 'In direct mode your key stays in your browser, and requests go from your browser straight to the model provider you configured, never through our servers. The provider\'s own privacy policy governs how it handles them.'],
        ],
      },
      {
        heading: ['保留与删除', 'Retention and deletion'],
        paragraphs: [
          ['未归档的已完成运行保留 30 天后自动清理；归档的运行和草稿保留到你删除为止。', 'Finished runs that are not archived are deleted after 30 days. Archived runs and drafts stay until you remove them.'],
          ['你可以在偏好设置中删除账号，账号及全部关联数据会立即删除。服务器每天备份一次，只保留最近 7 份，较旧的会被新备份顶替删除；部署等运维操作前的临时备份最迟在 14 天内清除。因此删除后的数据最多在备份里再保留约两周。', 'You can delete your account in Preferences; the account and all related data are removed immediately. The server is backed up daily and only the latest 7 backups are kept, older ones being replaced by new ones; temporary backups taken before maintenance are removed within 14 days. Deleted data may therefore remain in backups for up to about two weeks.'],
        ],
      },
      {
        heading: ['不做的事', 'What we do not do'],
        paragraphs: [
          ['不出售或共享你的数据，不接入第三方统计或广告脚本。', 'We do not sell or share your data, and we load no third-party analytics or ad scripts.'],
        ],
      },
      ...contact,
    ],
  },
  terms: {
    title: ['服务条款', 'Terms of service'],
    sections: [
      {
        heading: ['服务内容', 'The service'],
        paragraphs: [
          ['本站提供提示词练习与自动判题。目前处于内测阶段，功能和数据格式可能调整，服务可能中断。', 'This site offers prompt-writing practice with automatic grading. It is in a closed beta: features and data formats may change and the service may be interrupted.'],
        ],
      },
      {
        heading: ['你的责任', 'Your responsibilities'],
        paragraphs: [
          ['妥善保管账号和自己的模型 API Key。使用模型产生的费用由你与模型服务商结算，本站不承担。', 'Keep your account and your own model API key safe. Model usage charges are between you and the provider; we are not responsible for them.'],
          ['不得利用本站从事违法活动、攻击或滥用服务（包括批量注册、绕过限流）。违反者的账号可能被停用。', 'Do not use the site for unlawful purposes or to attack or abuse it, including bulk registration or bypassing rate limits. Violating accounts may be disabled.'],
        ],
      },
      {
        heading: ['内容与判题', 'Content and grading'],
        paragraphs: [
          ['你提交的提示词和模型输出归你所有，本站只为提供服务而存储和处理。判题结果仅供练习参考，不构成任何认证。', 'Prompts you submit and model outputs remain yours; we store and process them only to provide the service. Grades are for practice only and certify nothing.'],
        ],
      },
      {
        heading: ['免责与变更', 'Disclaimer and changes'],
        paragraphs: [
          ['服务按现状提供，不保证无错误或持续可用。条款修改后会更新生效日期，继续使用即视为接受。', 'The service is provided as is, without guarantees of being error-free or always available. When these terms change the effective date is updated; continued use means acceptance.'],
        ],
      },
      ...contact,
    ],
  },
}
