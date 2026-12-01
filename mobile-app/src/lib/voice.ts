/** Languages the widget can speak, shared by the audio settings page and TTS. */
export type VoiceLanguage = 'bn' | 'en' | 'ur' | 'hi' | 'es' | 'zh';

export interface VoiceLanguageOption {
  code: VoiceLanguage;
  /** English name shown in the list. */
  label: string;
  /** The language's own name. */
  native: string;
  /** BCP-47 locale for browser text-to-speech. */
  locale: string;
  /** Sentence spoken when the language is picked or tested. */
  sample: string;
}

export const DEFAULT_VOICE_LANGUAGE: VoiceLanguage = 'en';

export const VOICE_LANGUAGES: VoiceLanguageOption[] = [
  {
    code: 'bn',
    label: 'Bangla',
    native: 'বাংলা',
    locale: 'bn-BD',
    sample: 'ভয়েস অ্যালার্ট চালু আছে। আমি এখন আপনার চার্ট পড়তে প্রস্তুত।',
  },
  {
    code: 'en',
    label: 'English',
    native: 'English',
    locale: 'en-US',
    sample: 'Voice alerts are working. I am ready to read your chart.',
  },
  {
    code: 'ur',
    label: 'Urdu',
    native: 'اردو',
    locale: 'ur-PK',
    sample: 'وائس الرٹ چالو ہے۔ میں آپ کا چارٹ پڑھنے کے لیے تیار ہوں۔',
  },
  {
    code: 'hi',
    label: 'Hindi',
    native: 'हिन्दी',
    locale: 'hi-IN',
    sample: 'वॉइस अलर्ट चालू है। मैं आपका चार्ट पढ़ने के लिए तैयार हूं।',
  },
  {
    code: 'es',
    label: 'Spanish',
    native: 'Español',
    locale: 'es-ES',
    sample: 'Las alertas de voz funcionan. Estoy listo para leer tu gráfico.',
  },
  {
    code: 'zh',
    label: 'Chinese',
    native: '中文',
    locale: 'zh-CN',
    sample: '语音提醒已开启。我已准备好读取您的图表。',
  },
];

export function normalizeVoiceLanguage(value: string | null | undefined): VoiceLanguage {
  const code = String(value ?? '').trim().toLowerCase();
  const match = VOICE_LANGUAGES.find((option) => option.code === code);
  return match ? match.code : DEFAULT_VOICE_LANGUAGE;
}

export function voiceOption(code: VoiceLanguage): VoiceLanguageOption {
  return VOICE_LANGUAGES.find((option) => option.code === code) ?? VOICE_LANGUAGES[1];
}
