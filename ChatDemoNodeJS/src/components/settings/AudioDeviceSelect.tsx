import { useSettings, setAudioDeviceId } from '../../services/settings.js'
import { Select } from '../base/Select.js'
import { useTranslate } from '../../i18n/index.js'
import { useAudioDevices } from './useAudioDevices.js'

export const AudioDeviceSelect = ({ className }: { className?: string }) => {
    const t = useTranslate()
    const currentDeviceId = useSettings((state) => state.audioDeviceId)
    const { devices, hasPermission, requestPermission, loading } = useAudioDevices()

    const options = [
        { value: 'default', label: t('audioDeviceDefault') || 'По умолчанию' },
        ...devices.map((device) => ({
            value: device.deviceId,
            label: device.label,
        })),
    ]

    const validValue = currentDeviceId && devices.some((d) => d.deviceId === currentDeviceId)
        ? currentDeviceId
        : 'default'

    return (
        <div
            onClick={() => {
                // При клике запрашиваем разрешение, если его еще нет
                if (!hasPermission) void requestPermission()
            }}
        >
            <Select
                value={validValue}
                options={options}
                onChange={(value) => setAudioDeviceId(value === 'default' ? null : value)}
                placeholder={loading ? '...' : 'Mic'}
                ariaLabel={t('audioDeviceLabel') || 'Выбор микрофона'}
                disabled={loading}
                className={className}
            />
        </div>
    )
}