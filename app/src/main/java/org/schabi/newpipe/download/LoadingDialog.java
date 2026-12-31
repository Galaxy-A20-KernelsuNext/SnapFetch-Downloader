package org.schabi.newpipe.download;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;

import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.DownloadLoadingDialogBinding;
import org.schabi.newpipe.util.ThemeHelper;

public class LoadingDialog extends DialogFragment {
    private DownloadLoadingDialogBinding dialogLoadingBinding;
    private final @StringRes int title;

    public LoadingDialog() {
        this.title = R.string.loading_metadata_title;
    }

    public LoadingDialog(final @StringRes int title) {
        this.title = title;
    }

    @Override
    public void onCreate(@Nullable final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NO_TITLE, ThemeHelper.getDialogTheme(requireContext()));
        setCancelable(true);
    }

    @Override
    public void onStart() {
        super.onStart();
        final Dialog dialog = getDialog();
        if (dialog != null && dialog.getWindow() != null) {
            final Window window = dialog.getWindow();
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.getDecorView().setPadding(0, 0, 0, 0);
        }
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             final ViewGroup container,
                             final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.download_loading_dialog, container);
    }

    @Override
    public void onViewCreated(@NonNull final View view, @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        dialogLoadingBinding = DownloadLoadingDialogBinding.bind(view);

        final Context ctx = requireContext();
        final boolean isLight = ThemeHelper.isLightThemeSelected(ctx);
        final int sheetBg = ContextCompat.getColor(ctx,
                isLight ? R.color.light_dialog_background_color
                        : R.color.dark_dialog_background_color);
        final int cardBg = ContextCompat.getColor(ctx,
                isLight ? R.color.light_card_item_contrast_color
                        : R.color.dark_card_item_contrast_color);

        final float r = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 24,
                ctx.getResources().getDisplayMetrics());
        final GradientDrawable sheetDrawable = new GradientDrawable();
        sheetDrawable.setColor(sheetBg);
        sheetDrawable.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        dialogLoadingBinding.snapLoadingRoot.setBackground(sheetDrawable);
        dialogLoadingBinding.snapLoadingSkeleton.setCardBackgroundColor(cardBg);
    }

    @Override
    public void onDestroyView() {
        dialogLoadingBinding = null;
        super.onDestroyView();
    }
}
