import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:nlp_digitox/core/extensions/ext_num.dart';
import 'package:nlp_digitox/models/nudge_buddy_settings_model.dart';
import 'package:nlp_digitox/providers/nudge_buddy_provider.dart';
import 'package:nlp_digitox/ui/common/default_dropdown_tile.dart';
import 'package:nlp_digitox/ui/common/styled_text.dart';
import 'package:nlp_digitox/ui/common/surface_card.dart';
import 'package:nlp_digitox/ui/screens/home/dashboard/modern_dashboard_components.dart';

/// The "Digitox Buddy" settings card.
///
/// Deliberately small: a master switch, how hard it may tease, how often, whether
/// it may draw, and the hours it must stay quiet. Everything that could become a
/// wall of options — trigger thresholds, per-app rules — is derived rather than
/// exposed, because the point of the feature is that the user never has to
/// configure it precisely.
///
/// It also reports honestly: "Send a test" says nothing was sent when a guard
/// blocked it, instead of implying success.
class NudgeBuddyCard extends ConsumerStatefulWidget {
  const NudgeBuddyCard({super.key});

  @override
  ConsumerState<NudgeBuddyCard> createState() => _NudgeBuddyCardState();
}

class _NudgeBuddyCardState extends ConsumerState<NudgeBuddyCard> {
  bool _sendingTest = false;

  Future<void> _sendTest() async {
    setState(() => _sendingTest = true);
    final sent = await ref.read(nudgeBuddyProvider.notifier).sendTestNudge();
    if (!mounted) return;
    setState(() => _sendingTest = false);

    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        behavior: SnackBarBehavior.floating,
        content: Text(
          sent
              ? 'Nudge sent - check your notifications.'
              : 'Nothing was sent. Set a daily goal, turn Buddy on, and make '
                  'sure notifications are allowed.',
        ),
      ),
    );
  }

  Future<void> _pickQuietHours(NudgeBuddySettings settings) async {
    final start = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(
        hour: settings.quietStartMin >= 0 ? settings.quietStartMin ~/ 60 : 22,
        minute: settings.quietStartMin >= 0 ? settings.quietStartMin % 60 : 0,
      ),
      helpText: 'Quiet hours start',
    );
    if (start == null || !mounted) return;

    final end = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(
        hour: settings.quietEndMin >= 0 ? settings.quietEndMin ~/ 60 : 7,
        minute: settings.quietEndMin >= 0 ? settings.quietEndMin % 60 : 0,
      ),
      helpText: 'Quiet hours end',
    );
    if (end == null) return;

    await ref.read(nudgeBuddyProvider.notifier).setQuietHours(
          startMin: (start.hour * 60) + start.minute,
          endMin: (end.hour * 60) + end.minute,
        );
  }

  @override
  Widget build(BuildContext context) {
    final colorScheme = Theme.of(context).colorScheme;
    final settings = ref.watch(nudgeBuddyProvider);
    final notifier = ref.read(nudgeBuddyProvider.notifier);

    return SurfaceCard(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ModernSettingsTile(
            title: 'Digitox Buddy',
            subtitle: settings.enabled
                ? 'Checks in on your screen time, with jokes when it reads the room right.'
                : 'Off - nothing is sent.',
            icon: FluentIcons.chat_20_regular,
            iconColor: colorScheme.primary,
            value: settings.enabled,
            onChanged: (value) => notifier.setEnabled(value),
          ),

          if (settings.enabled) ...[
            8.vBox,

            DefaultDropdownTile<int>(
              titleText: 'How cheeky',
              dialogIcon: FluentIcons.emoji_20_filled,
              leadingIcon: FluentIcons.emoji_20_regular,
              value: settings.roastLevel,
              onSelected: notifier.setRoastLevel,
              items: [
                DefaultDropdownItem(
                  label: 'Off - kind only',
                  value: NudgeBuddySettings.roastOff,
                ),
                DefaultDropdownItem(
                  label: 'Gentle',
                  value: NudgeBuddySettings.roastGentle,
                ),
                DefaultDropdownItem(
                  label: 'Playful',
                  value: NudgeBuddySettings.roastPlayful,
                ),
                DefaultDropdownItem(
                  label: 'Savage',
                  value: NudgeBuddySettings.roastSavage,
                ),
              ],
            ),

            // The safety rule sits where the control is, not buried in docs.
            Padding(
              padding: const EdgeInsets.only(left: 8, top: 6),
              child: StyledText(
                'On a low-mood day Buddy stays kind, whatever this is set to.',
                fontSize: 11,
                color: colorScheme.onSurface.withValues(alpha: 0.6),
              ),
            ),

            8.vBox,

            DefaultDropdownTile<int>(
              titleText: 'Most per day',
              dialogIcon: FluentIcons.calendar_20_filled,
              leadingIcon: FluentIcons.calendar_20_regular,
              value: settings.maxPerDay,
              onSelected: notifier.setMaxPerDay,
              items: [
                DefaultDropdownItem(label: '1', value: 1),
                DefaultDropdownItem(label: '2', value: 2),
                DefaultDropdownItem(label: '4', value: 4),
                DefaultDropdownItem(label: '6', value: 6),
              ],
            ),

            8.vBox,

            ModernSettingsTile(
              title: 'Attach a meme',
              subtitle: 'Adds a picture to the notification.',
              icon: FluentIcons.image_20_regular,
              iconColor: colorScheme.tertiary,
              value: settings.memes,
              onChanged: (value) => notifier.setMemes(value),
            ),

            8.vBox,

            ModernListTile(
              title: 'Quiet hours',
              subtitle: settings.hasQuietHours
                  ? '${NudgeBuddySettings.formatMinuteOfDay(settings.quietStartMin)}'
                      ' - ${NudgeBuddySettings.formatMinuteOfDay(settings.quietEndMin)}'
                  : 'No quiet hours set',
              icon: FluentIcons.weather_moon_20_regular,
              iconColor: colorScheme.secondary,
              onTap: () => _pickQuietHours(settings),
            ),

            if (settings.hasQuietHours)
              Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: notifier.clearQuietHours,
                  child: const Text('Clear quiet hours'),
                ),
              ),

            8.vBox,

            ModernListTile(
              title: 'Send a test nudge',
              subtitle: _sendingTest
                  ? 'Sending...'
                  : 'Fires one now, so you can hear it and see the layout.',
              icon: FluentIcons.send_20_regular,
              iconColor: colorScheme.primary,
              onTap: _sendingTest ? null : _sendTest,
            ),
          ],
        ],
      ),
    );
  }
}
