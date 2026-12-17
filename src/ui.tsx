/** Shared dark-theme building blocks. */
import type { ReactNode } from 'react';
import {
  Pressable,
  StyleSheet,
  Text,
  TextInput,
  View,
  type TextInputProps,
} from 'react-native';

export const colors = {
  background: '#0B1020',
  surface: '#161D33',
  border: '#2A3352',
  text: '#F4F6FF',
  muted: '#A7B0CC',
  primary: '#65E8CD',
  success: '#65E8CD',
  danger: '#C53649',
  warning: '#F5A524',
};

type Tone = 'primary' | 'secondary' | 'success' | 'danger';

export function Button({
  label,
  onPress,
  tone = 'primary',
  disabled,
  grow,
}: {
  label: string;
  onPress: () => void;
  tone?: Tone;
  disabled?: boolean;
  grow?: boolean;
}) {
  const background = {
    primary: colors.primary,
    secondary: colors.surface,
    success: colors.success,
    danger: colors.danger,
  }[tone];
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: !!disabled }}
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        styles.button,
        { backgroundColor: background },
        tone === 'secondary' && styles.outlined,
        grow && styles.grow,
        (pressed || disabled) && styles.dim,
      ]}
    >
      <Text
        style={[
          styles.buttonLabel,
          (tone === 'primary' || tone === 'success') && styles.darkLabel,
        ]}
      >
        {label}
      </Text>
    </Pressable>
  );
}

export function Card({ children }: { children: ReactNode }) {
  return <View style={styles.card}>{children}</View>;
}

export function Title({ children }: { children: ReactNode }) {
  return (
    <Text accessibilityRole="header" style={styles.title}>
      {children}
    </Text>
  );
}

export function Body({ children }: { children: ReactNode }) {
  return <Text style={styles.body}>{children}</Text>;
}

export function Detail({ label, value }: { label: string; value: string }) {
  return (
    <View accessible style={styles.detail}>
      <Text style={styles.body}>{label}</Text>
      <Text selectable style={styles.value}>
        {value}
      </Text>
    </View>
  );
}

export function Field({ label, ...input }: { label: string } & TextInputProps) {
  return (
    <View>
      <Text style={styles.body}>{label}</Text>
      <TextInput
        accessibilityLabel={label}
        placeholderTextColor={colors.muted}
        autoCorrect={false}
        style={styles.input}
        {...input}
      />
    </View>
  );
}

export function Banner({
  message,
  tone,
}: {
  message: string;
  tone: 'info' | 'error';
}) {
  return (
    <View
      accessibilityLiveRegion="polite"
      style={[
        styles.banner,
        { borderColor: tone === 'error' ? colors.danger : colors.primary },
      ]}
    >
      <Text style={styles.value}>{message}</Text>
    </View>
  );
}

const styles = StyleSheet.create({
  button: {
    minHeight: 52,
    borderRadius: 14,
    paddingHorizontal: 18,
    paddingVertical: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  outlined: { borderWidth: 1, borderColor: colors.border },
  grow: { flexGrow: 1, flexBasis: '40%' },
  dim: { opacity: 0.6 },
  buttonLabel: { color: colors.text, fontSize: 16, fontWeight: '700' },
  darkLabel: { color: colors.background },
  card: {
    backgroundColor: colors.surface,
    borderRadius: 18,
    padding: 16,
    gap: 12,
  },
  title: { color: colors.text, fontSize: 26, fontWeight: '800' },
  body: { color: colors.muted, fontSize: 15, lineHeight: 21 },
  value: { color: colors.text, fontSize: 17, fontWeight: '600', flexShrink: 1 },
  detail: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    gap: 12,
  },
  input: {
    marginTop: 6,
    minHeight: 48,
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: 12,
    paddingHorizontal: 14,
    color: colors.text,
    fontSize: 18,
  },
  banner: {
    borderWidth: 1,
    borderRadius: 12,
    padding: 12,
    backgroundColor: colors.surface,
  },
});
