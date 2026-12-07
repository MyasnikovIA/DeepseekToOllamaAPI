import { useTranslate } from '../../i18n/index.js'
import { memo, useEffect, useMemo, useReducer, useState } from 'react'
import Prism from 'prismjs'
import {
  getHighlightLang,
  isHighlightLoaded,
  loadHighlight,
} from '../../services/markdown/highlight.js'
import { IconCheckOutline16, IconCopyOutline16 } from '../base/icons.js'
import { showToast } from '../base/toastState.js'
import { copyText } from '../../utils/clipboard.js'
import { MermaidDiagram } from './MermaidDiagram.js'
import { HtmlPreview } from './HtmlPreview.js'
import { JsExecutor } from './JsExecutor.js'
import styles from './CodeBlock.module.css'

const CodeInfoRow = ({
  code,
  infostring,
  showPreview,
  onTogglePreview,
  previewLabel,
  codeLabel,
}: {
  code: string
  infostring: string
  showPreview: boolean
  onTogglePreview?: () => void
  previewLabel?: string
  codeLabel?: string
}) => {
  const t = useTranslate()
  const [copied, setCopied] = useState(false)
  return (
    <div className={styles.container}>
      {onTogglePreview ? (
        <div className="md-code-block-switch" aria-label={previewLabel}>
          <button
            type="button"
            className={styles.button}
            aria-pressed={showPreview}
            onClick={() => !showPreview && onTogglePreview()}
          >
            {previewLabel}
          </button>
          <button
            type="button"
            className={styles.button}
            aria-pressed={!showPreview}
            onClick={() => showPreview && onTogglePreview()}
          >
            {codeLabel}
          </button>
        </div>
      ) : (
        <span className={styles.name}>{infostring}</span>
      )}
      <button
        type="button"
        className={styles.button}
        onClick={async () => {
          if (!(await copyText(code))) {
            showToast({ key: 'copyFailed' })
            return
          }
          setCopied(true)
          setTimeout(() => setCopied(false), 1500)
        }}
      >
        {copied ? <IconCheckOutline16 /> : <IconCopyOutline16 />}
        <span>{t(copied ? 'copied' : 'copy')}</span>
      </button>
    </div>
  )
}

export const CodeBlock = memo(function CodeBlock({
  code,
  infostring,
  loading = false,
}: {
  code: string
  infostring: string
  loading?: boolean
}) {
  const t = useTranslate()
  const lang = infostring.toLowerCase()
  const isMermaid = lang === 'mermaid'
  const isHtml = lang === 'html' || lang === 'htm'
  const isJsExec = lang === 'js-exec'

  // JS и HTML выполняем только после завершения стрима
  const canPreview = (isHtml || isJsExec) && !loading
  const [showPreview, setShowPreview] = useState(true)

  const rerender = useReducer((n: number) => n + 1, 0)[1]
  const highlightLang = getHighlightLang(infostring)
  const loaded = highlightLang !== null && isHighlightLoaded(highlightLang)

  useEffect(() => {
    if (highlightLang === null || loaded) {
      return
    }
    let unmounted = false
    loadHighlight(highlightLang).then(() => {
      if (!unmounted) {
        rerender()
      }
    })
    return () => {
      unmounted = true
    }
  }, [highlightLang, loaded, rerender])

  const renderedHtml = useMemo(() => {
    const name = highlightLang !== null && loaded ? highlightLang : 'plaintext'
    return Prism.highlight(code, Prism.languages[name], name)
  }, [code, highlightLang, loaded])

  const showDiagram = isMermaid && showPreview
  const showFrame = isHtml && canPreview && showPreview
  const showJs = isJsExec && canPreview && showPreview

  const toggle = () => setShowPreview((show) => !show)

  return (
    <div className="md-code-block">
      <div className="md-code-block-banner">
        <CodeInfoRow
          code={code}
          infostring={infostring}
          showPreview={showPreview}
          onTogglePreview={
            isMermaid || (isHtml && canPreview) || (isJsExec && canPreview) ? toggle : undefined
          }
          previewLabel={
            isMermaid ? t('mermaidDiagram') : isHtml ? t('htmlPreview') : isJsExec ? t('jsExecTitle') : undefined
          }
          codeLabel={isMermaid ? t('mermaidCode') : isHtml ? t('htmlCode') : isJsExec ? t('jsCode') : undefined}
        />
      </div>
      {showDiagram ? (
        <MermaidDiagram code={code} loading={loading} />
      ) : showFrame ? (
        <HtmlPreview html={code} />
      ) : showJs ? (
        <JsExecutor code={code} />
      ) : (
        <pre dangerouslySetInnerHTML={{ __html: renderedHtml }}></pre>
      )}
    </div>
  )
})