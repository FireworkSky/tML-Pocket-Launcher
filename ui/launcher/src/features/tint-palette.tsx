import { useState } from 'react';
import { useTranslation } from '../i18n';
import { Button } from '../components/ui';
import { Slider } from '../components/form-controls';
import { hexToRgb, rgbToHex, tintGradient, type TintRGB } from '../domain/background-tint';

export function TintPalette({
  value,
  onApply,
  onCancel,
}: {
  value: string;
  onApply: (tint: string) => void;
  onCancel: () => void;
}) {
  const { t } = useTranslation();
  const [rgb, setRgb] = useState<TintRGB>(() => hexToRgb(value));
  const tint = rgbToHex(rgb);
  return (
    <div className="tint-palette">
      <div className="tint-preview" style={{ background: tintGradient(tint) }} />
      <div className="tint-value">{tint.toUpperCase()}</div>
      {(['R', 'G', 'B'] as const).map((channel, index) => (
        <div className="tint-channel" key={channel}>
          <span>{channel}</span>
          <Slider
            id={`tint-${channel.toLowerCase()}`}
            label={t('{channel} 通道', { channel })}
            value={rgb[index]}
            min={0}
            max={255}
            unit=""
            onChange={(next) =>
              setRgb(
                (current) =>
                  current.map((component, position) =>
                    position === index ? next : component,
                  ) as TintRGB,
              )
            }
          />
        </div>
      ))}
      <div className="dialog-actions">
        <Button variant="ghost" data-action="cancel-tint" onClick={onCancel}>
          {t('取消')}
        </Button>
        <Button data-action="apply-tint" onClick={() => onApply(tint)}>
          {t('确定')}
        </Button>
      </div>
    </div>
  );
}
