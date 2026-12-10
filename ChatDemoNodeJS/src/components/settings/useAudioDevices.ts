import { useEffect, useState, useCallback } from 'react'

export type AudioDevice = {
    deviceId: string
    label: string
}

/**
 * Хук для получения списка микрофонов.
 * Примечание: Браузер показывает реальные названия устройств только после того,
 * как пользователь дал разрешение на микрофон хотя бы один раз.
 */
export const useAudioDevices = () => {
    const [devices, setDevices] = useState<AudioDevice[]>([])
    const [hasPermission, setHasPermission] = useState(false)
    const [loading, setLoading] = useState(false)

    const updateDevices = useCallback(async () => {
        try {
            const allDevices = await navigator.mediaDevices.enumerateDevices()
            const audioInputs = allDevices
                .filter((device) => device.kind === 'audioinput')
                .map((device, index) => ({
                    deviceId: device.deviceId,
                    label: device.label || `Микрофон ${index + 1}`,
                }))

            setDevices(audioInputs)

            // Если хотя бы у одного устройства есть метка (label), значит разрешение получено
            if (audioInputs.some((d) => d.label !== `Микрофон 1` && !d.label.startsWith('Микрофон'))) {
                setHasPermission(true)
            }
        } catch (err) {
            console.error('Ошибка при получении списка микрофонов:', err)
        }
    }, [])

    // Запрос разрешения (вызывается при клике на выпадающий список, если разрешения еще нет)
    const requestPermission = useCallback(async () => {
        if (hasPermission || loading) return
        setLoading(true)
        try {
            // Запрашиваем доступ
            const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
            // Сразу останавливаем поток, нам нужно было только разрешение
            stream.getTracks().forEach((track) => track.stop())
            setHasPermission(true)
            await updateDevices()
        } catch (err) {
            console.error('Пользователь отклонил доступ к микрофону:', err)
        } finally {
            setLoading(false)
        }
    }, [hasPermission, loading, updateDevices])

    useEffect(() => {
        // Первичная загрузка
        void updateDevices()

        // Слушаем изменения (подключение/отключение микрофонов)
        const handleDeviceChange = () => void updateDevices()
        navigator.mediaDevices.addEventListener('devicechange', handleDeviceChange)

        return () => {
            navigator.mediaDevices.removeEventListener('devicechange', handleDeviceChange)
        }
    }, [updateDevices])

    return { devices, hasPermission, requestPermission, loading, updateDevices }
}