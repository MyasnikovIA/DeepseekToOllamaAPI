import { useState, useEffect, useCallback } from 'react'
import { useTranslate } from '../../i18n/index.js'
import styles from './JsExecutor.module.css'

/**
 * Компонент для выполнения JS-кода из ответа LLM.
 * Код исполняется в глобальном контексте браузера (доступен document, window).
 */
export const JsExecutor = ({ code }: { code: string }) => {
  const t = useTranslate()
  const [status, setStatus] = useState<'idle' | 'running' | 'success' | 'error'>('idle')
  const [outputs, setOutputs] = useState<string[]>([])

  // Выполнение кода
  const run = useCallback(() => {
    setStatus('running')
    setOutputs([])
    const logs: string[] = []

    // Перехватываем console.log для вывода в UI
    const originalLog = console.log
    console.log = (...args: any[]) => {
      originalLog(...args)
      const msg = args.map(a =>
        typeof a === 'object' ? JSON.stringify(a, null, 2) : String(a)
      ).join(' ')
      logs.push(msg)
    }

    // Даем React отрисовать состояние "Running..."
    setTimeout(() => {
      try {
        // Используем new Function для изоляции области видимости
        // (переменные не утекают в window, если не объявлены через var)
        const func = new Function(code)
        const result = func()

        if (result !== undefined) {
          logs.push(`Return: ${typeof result === 'object' ? JSON.stringify(result) : String(result)}`)
        }
        setStatus('success')
     } catch (err) {
        setStatus('error')
        let errMsg = err instanceof Error ? err.message : String(err)

        // Если LLM забыла определить функцию внутри директивы
        if (errMsg.includes('is not defined')) {
          errMsg += "\n\nHint: The LLM probably defined the function in a separate code block instead of inside the `[FETCH] js:` directive."
        }

        logs.push(`Error: ${errMsg}`)
      } finally {
        console.log = originalLog
        setOutputs(logs)
      }
    }, 50)
  }, [code])

  // Автоматический запуск при монтировании (когда стриминг завершен)
  useEffect(() => {
    run()
  }, [run])

  return (
    <div className={styles.container}>
      <div className={styles.header}>
        <span className={styles.title}>
          {t('jsExecTitle')}
          {status === 'running' && <span className={styles.spinner} />}
          {status === 'success' && <span className={styles.badgeSuccess}>OK</span>}
          {status === 'error' && <span className={styles.badgeError}>ERR</span>}
        </span>
        <button
          type="button"
          className={styles.runButton}
          onClick={run}
          disabled={status === 'running'}
        >
          {t('jsRunAgain')}
        </button>
      </div>

      {outputs.length > 0 && (
        <div className={styles.console}>
          {outputs.map((line, i) => (
            <div key={i} className={styles.logLine}>{line}</div>
          ))}
        </div>
      )}
    </div>
  )
}