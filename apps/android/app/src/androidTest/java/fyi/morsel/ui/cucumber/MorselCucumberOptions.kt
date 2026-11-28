package fyi.morsel.ui.cucumber

import io.cucumber.junit.CucumberOptions

@Suppress("DEPRECATION")
@CucumberOptions(
    features = ["features"],
    glue = ["fyi.morsel.ui.cucumber"]
)
class MorselCucumberOptions
