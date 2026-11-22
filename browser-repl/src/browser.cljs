(ns browser)

(defn status []
  {:title (.-title js/document)
   :url (.-href js/location)})
