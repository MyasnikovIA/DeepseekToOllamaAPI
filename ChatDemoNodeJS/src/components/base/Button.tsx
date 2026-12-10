import clsx from 'clsx'
import { forwardRef, type ButtonHTMLAttributes } from 'react'
import styles from './Button.module.css'

export const Button = forwardRef<
    HTMLButtonElement,
    {
      variant?: 'primary' | 'outlined' | 'danger' | 'dangerOutlined'
      size?: 'l' | 'm' | 's'
      block?: boolean
    } & ButtonHTMLAttributes<HTMLButtonElement>
>(({ variant = 'primary', size = 'l', block = false, className, ...props }, ref) => (
    <button
        ref={ref}
        type="button"
        className={clsx(styles.button, styles[variant], styles[size], block && styles.block, className)}
        {...props}
    />
))

Button.displayName = 'Button'