import 'package:fluentui_system_icons/fluentui_system_icons.dart';
import 'package:flutter/material.dart';
import 'package:flutter_animate/flutter_animate.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:nlp_digitox/config/hero_tags.dart';
import 'package:nlp_digitox/core/extensions/ext_build_context.dart';
import 'package:nlp_digitox/providers/system/parental_controls_provider.dart';
import 'package:nlp_digitox/providers/system/permissions_provider.dart';
import 'package:nlp_digitox/ui/dialogs/confirmation_dialog.dart';
import 'package:nlp_digitox/ui/permissions/accessibility_permission_card.dart';
import 'package:nlp_digitox/ui/screens/home/dashboard/modern_dashboard_components.dart';
import 'package:nlp_digitox/ui/transitions/default_hero.dart';

/// Tile that toggles tamper protection.
///
/// While active, the accessibility service bounces the user out of the three
/// screens that would remove or neuter the app — App info (Uninstall / Force
/// stop), Digitox's own Accessibility detail page, and the system uninstall
/// dialog — except during the configured uninstall window.
///
/// It deliberately does **not** hold the Device Admin role any more: banking and
/// anti-tamper SDKs enumerate active admins and flagged the device as risky,
/// and the role was only ever used as a flag. See `TamperProtection` and
/// `TamperGuard` on the native side.
class AdminPermissionTile extends ConsumerWidget {
  const AdminPermissionTile({super.key});

  /// Handles the toggle. `isAdminEnabled` is the current switch state — the
  /// user is asking to move to its opposite.
  Future<void> _toggleTamperProtection(
    BuildContext context,
    WidgetRef ref,
    bool isAdminEnabled,
  ) async {
    /// Device Admin cannot do anything useful without the accessibility
    /// service (that is what actually blocks the Settings screen), so ask
    /// for it first when it is missing.
    if (!ref.read(permissionProvider).haveAccessibilityPermission) {
      const AccessibilityPermissionCard()
          .showAccessibilityPermissionSheet(context, ref);
      return;
    }

    if (isAdminEnabled) {
      /// User wants to disable — only allowed inside the uninstall window.
      if (ref
          .read(parentalControlsProvider.notifier)
          .isBetweenUninstallWindow) {
        await ref.read(permissionProvider.notifier).disableTamperProtection();
      } else {
        context.showSnackAlert(
          context.locale.permission_admin_snack_alert,
          icon: FluentIcons.shield_keyhole_20_filled,
        );
      }
      return;
    }

    /// User wants to enable — confirm first.
    ///
    /// There is no OS permission dialog to follow: the toggle is stored, and the
    /// already-running accessibility service starts enforcing it immediately.
    /// The confirmation dialog is all the consent this needs.
    final isConfirm = await showConfirmationDialog(
      context: context,
      heroTag: HeroTags.tamperProtectionTileTag,
      icon: FluentIcons.shield_keyhole_20_filled,
      title: context.locale.tamper_protection_tile_title,
      info: context.locale.tamper_protection_confirmation_dialog_info,
      positiveLabel: context.locale.permission_button_grant_permission,
    );

    await Future.delayed(400.ms);
    if (!isConfirm || !context.mounted) return;

    await ref.read(permissionProvider.notifier).enableTamperProtection();
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final haveTamperProtection =
        ref.watch(permissionProvider.select((v) => v.haveTamperProtection));
    final haveAccessibilityPermission = ref
        .watch(permissionProvider.select((v) => v.haveAccessibilityPermission));
    final colorScheme = Theme.of(context).colorScheme;

    return DefaultHero(
      tag: HeroTags.tamperProtectionTileTag,
      child: ModernSettingsTile(
        title: context.locale.tamper_protection_tile_title,
        subtitle: context.locale.tamper_protection_tile_subtitle,
        icon: FluentIcons.shield_keyhole_20_regular,
        iconColor: colorScheme.primary,
        // Both are required for the switch to read as "on": the guard lives
        // inside the accessibility service, so a stored preference with no
        // service is not actually protecting anything.
        value: haveTamperProtection && haveAccessibilityPermission,
        onChanged: (_) =>
            _toggleTamperProtection(context, ref, haveTamperProtection),
      ),
    );
  }
}
