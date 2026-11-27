/*
 * Copyright 2026 youngmonkeys.org
 *
 * Licensed under the ezyplatform, Version 1.0.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://youngmonkeys.org/licenses/ezyplatform-1.0.0.txt
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
*/

package org.youngmonkeys.ezyrag.web.test.controller.view;

import com.tvd12.ezyhttp.server.core.annotation.Controller;
import org.youngmonkeys.ecommerce.web.controller.service.WebProductControllerService;
import org.youngmonkeys.ecommerce.web.controller.view.WebProductController;
import org.youngmonkeys.ecommerce.web.manager.WebEcommercePageFragmentManager;
import org.youngmonkeys.ecommerce.web.service.WebProductCurrencyService;
import org.youngmonkeys.ezyplatform.web.controller.service.WebLanguageControllerService;
import org.youngmonkeys.ezyplatform.web.event.WebEventHandlerManager;

@Controller
public class TestProductController extends WebProductController {

    public TestProductController(
        WebEventHandlerManager eventHandlerManager,
        WebEcommercePageFragmentManager pageFragmentManager,
        WebProductCurrencyService currencyService,
        WebLanguageControllerService languageControllerService,
        WebProductControllerService productControllerService
    ) {
        super(
            eventHandlerManager,
            pageFragmentManager,
            currencyService,
            languageControllerService,
            productControllerService
        );
    }
}
