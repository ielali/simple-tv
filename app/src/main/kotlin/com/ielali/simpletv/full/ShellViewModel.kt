package com.ielali.simpletv.full

import androidx.lifecycle.ViewModel
import com.ielali.simpletv.tv.ShellController

/** Keeps Full mode's shell (the open tab, focus, the TV mode dialog) across a language change's recreation. */
class ShellViewModel : ViewModel() {
    val shell = ShellController()
}
