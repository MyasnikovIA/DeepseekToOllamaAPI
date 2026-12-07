import { memo } from 'react'
import { useTranslate } from '../../i18n/index.js'
import styles from './HtmlPreview.module.css'

/**
 * Песочница iframe для HTML из ответа LLM.
 *
 * sandbox намеренно НЕ содержит allow-same-origin:
 *   - приложение и iframe оказываются в разных origin (iframe получает "null");
 *   - скрипты внутри iframe не могут дотянуться до DOM родителя, localStorage,
 *     cookies и т.п., поэтому XSS-атака из ответа модели ограничена самим iframe;
 *   - allow-scripts разрешает исполнять JS — это то, что нужно для «LLM выполняет
 *     скрипты прямо в окне чата».
 * allow-forms / allow-modals / allow-popups / allow-downloads нужны, чтобы
 * типичная страница (форма, alert, window.open, ссылки на скачивание) работала.
 * allow-popups-to-escape-sandbox — чтобы открытые ссылки не наследовали sandbox.
 */
const SANDBOX = [
  'allow-scripts',
  'allow-forms',
  'allow-modals',
  'allow-popups',
  'allow-popups-to-escape-sandbox',
  'allow-downloads',
].join(' ')

/**
 * srcdoc всегда трактуется как полноценный документ, поэтому внутрь можно класть
 * как <!DOCTYPE html><html>…</html>, так и просто фрагмент — браузер обернёт его сам.
 */
export const HtmlPreview = memo(function HtmlPreview({ html }: { html: string }) {
  const t = useTranslate()
  return (
    <iframe
      className={styles.frame}
      sandbox={SANDBOX}
      srcDoc={html}
      title={t('htmlPreviewTitle')}
      referrerPolicy="no-referrer"
    />
  )
})